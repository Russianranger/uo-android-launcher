using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Memento;

// Only identifiers, a closed set of operations and a stack quantity cross this
// boundary. Never accept executable text, game coordinates or raw input here.
[JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
internal sealed record ItemRequest(int v, string session, long seq, long id, uint playerId,
    long revision, uint itemId, string action, uint destination, int amount);

internal sealed partial class Companion
{
    sealed record ItemResult(long id, string status);
    sealed record Dispatch(ItemRequest Request, long Deadline);
    sealed record PublishedBag(long Sequence, long Deadline, CompanionReader.Inventory Bag);

    // The worker is the sole owner of the receipt, published frames and high
    // water mark. Only the two interlocked slots cross the game thread boundary.
    readonly Queue<PublishedBag> recent = new();
    long lastRequest;
    uint activePlayer;
    ItemResult receipt, completed;
    Dispatch dispatch;

    void ResetItems(uint player)
    {
        activePlayer = player;
        recent.Clear();
        receipt = null;
        Interlocked.Exchange(ref dispatch, null);
        Interlocked.Exchange(ref completed, null);
    }

    void RememberBag(CompanionReader.Inventory bag, long seq, long now)
    {
        if (bag == null) { recent.Clear(); return; }
        while (recent.Count >= 20 || (recent.Count > 0 && recent.Peek().Deadline <= now)) recent.Dequeue();
        recent.Enqueue(new PublishedBag(seq, now + 3 * Stopwatch.Frequency, bag));
    }

    ItemRequest ClaimItem()
    {
        if (!File.Exists(itemFile)) return null;
        string claimed = itemFile + "." + session + ".tmp";
        try
        {
            // Claim exactly one atomic publication. Never unlink a later request.
            File.Move(itemFile, claimed, overwrite: true);
            if ((File.GetAttributes(claimed) & (FileAttributes.ReparsePoint | FileAttributes.Directory)) != 0)
                return null;
            using var input = new FileStream(claimed, FileMode.Open, FileAccess.Read, FileShare.Read | FileShare.Delete);
            if (input.Length is < 2 or > 1024) return null;
            Span<byte> json = stackalloc byte[(int)input.Length];
            input.ReadExactly(json);
            return JsonSerializer.Deserialize<ItemRequest>(json);
        }
        catch { return null; } // A malformed or cancelled tap cannot stop the normal feed.
        finally { try { File.Delete(claimed); } catch { } }
    }

    // Called only by the worker, with a sample taken during the last game update.
    bool ProcessItem(Sample sample, long now)
    {
        uint player = sample.Player?.Id ?? 0;
        if (player != activePlayer) ResetItems(player);
        ItemResult result = Interlocked.Exchange(ref completed, null);
        if (result != null) receipt = result;
        ItemRequest tap = ClaimItem();
        if (tap == null || tap.v != 1 || tap.session != session || tap.id <= lastRequest ||
            player == 0 || tap.playerId != player || !Visible()) return result != null;
        lastRequest = tap.id;
        PublishedBag frame = recent.FirstOrDefault(f => f.Sequence == tap.seq);
        string reject = null;
        if (!sample.Source.ItemActionsAvailable) reject = "unavailable";
        else if (frame == null || frame.Deadline <= now) reject = "expired";
        else if (tap.revision != frame.Bag.revision ||
                sample.Player.Inventory?.revision != (tap.revision & ~255L)) reject = "changed";
        else if (!Allowed(tap, frame.Bag)) reject = "invalid";
        else
        {
            // Even if the game freezes after the worker receives this request,
            // it cannot turn into a delayed item action on resuming.
            long deadline = Math.Min(frame.Deadline, now + Stopwatch.Frequency / 2);
            if (Interlocked.CompareExchange(ref dispatch, new Dispatch(tap, deadline), null) != null)
                reject = "busy";
        }
        if (reject != null) receipt = new ItemResult(tap.id, reject);
        return result != null || reject != null;
    }

    static bool Allowed(ItemRequest tap, CompanionReader.Inventory bag)
    {
        if (tap.itemId == 0 || tap.amount is < 1 or > 65535) return false;
        // The root backpack has a separate serial and can be opened when the
        // game has not yet supplied any item rows.
        if (tap.itemId == bag.packId) return tap.action == "use" && tap.amount == 1 && tap.destination == 0;
        // Match only rows that were actually published, including byte-limited frames.
        var item = Array.Find(bag.items, row => row.id == tap.itemId);
        if (item.id == 0) return false;
        bool equipped = !string.IsNullOrEmpty(item.layer);
        return tap.action switch
        {
            "use" => tap.amount == 1 && tap.destination == 0,
            "equip" => !equipped && item.wearable && tap.amount == 1 && tap.destination == 0,
            "unequip" => equipped && tap.amount == 1 && tap.destination != 0 && tap.destination == bag.packId,
            "move" => !equipped && tap.amount <= item.amount && tap.destination != 0 &&
                tap.destination != item.id && tap.destination != item.parent &&
                (tap.destination == bag.packId || bag.items.Any(r => r.id == tap.destination && r.bag)),
            _ => false
        };
    }

    // The game thread never touches a file or waits on a worker. The live
    // character, chain of containers and game interaction state are checked
    // again by ExecuteItem before calling the client's normal item functions.
    bool DispatchItem(CompanionReader source, long now)
    {
        if (Volatile.Read(ref dispatch) == null) return false;
        var work = Interlocked.Exchange(ref dispatch, null);
        if (work == null) return false;
        string status;
        try
        {
            status = now >= work.Deadline || source != Volatile.Read(ref reader) ?
                "expired" : source.ExecuteItem(work.Request);
        }
        catch { status = "failed"; }
        Interlocked.Exchange(ref completed, new ItemResult(work.Request.id, status));
        return true;
    }
}
