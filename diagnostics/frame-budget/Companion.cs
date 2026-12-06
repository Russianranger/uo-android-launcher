using System.Diagnostics;
using System.Reflection;
using System.Text.Json;

namespace Memento;

// Only the APK's checksum-qualified frame helper is given these environment
// variables. Item requests go through the current client on its game thread.
internal sealed partial class Companion
{
    readonly string file, marker, session, itemFile;
    readonly long interval;
    readonly AutoResetEvent wake = new(false);
    CompanionReader reader;
    long nextSample;
    Sample pending;
    string sampleFailure;
    bool sampleReported;
    sealed record Sample(CompanionReader Source, CompanionReader.Player Player);

    // Keep all logging on the worker. Never include character data, paths or exception messages.
    static void Trace(string state)
    {
        try { Console.Error.WriteLine("MEMENTO_COMPANION " + state); } catch { }
    }

    Companion(string file, string session, int hz)
    {
        this.file = file;
        this.session = session;
        marker = Path.Combine(Path.GetDirectoryName(file)!, "companion.visible");
        itemFile = Path.Combine(Path.GetDirectoryName(file)!, "companion.item.json");
        interval = Stopwatch.Frequency / hz;
    }

    internal static Companion TryStart()
    {
        try
        {
            string file = Environment.GetEnvironmentVariable("MEMENTO_COMPANION_FILE");
            if (string.IsNullOrEmpty(file) || !Path.IsPathFullyQualified(file) ||
                Path.GetFileName(file) != "companion.json") return null;
            string session = Environment.GetEnvironmentVariable("MEMENTO_COMPANION_SESSION");
            string rate = Environment.GetEnvironmentVariable("MEMENTO_COMPANION_HZ");
            if (session?.Length != 32 || !session.All(char.IsAsciiHexDigitLower) ||
                rate is not ("2" or "5")) return null;
            var producer = new Companion(file, session, rate == "5" ? 5 : 2);
            new Thread(producer.Run) { IsBackground = true, Name = "Memento companion" }.Start();
            return producer;
        }
        catch { return null; } // Never prevent the imported client from starting.
    }

    // Called on the game thread, including during Update's exception cleanup.
    // One replaceable slot. No filesystem, serialization or waiting for a reader.
    internal void OnUpdate(long now)
    {
        var source = Volatile.Read(ref reader);
        if (source == null) return;
        if (!DispatchItem(source, now) && now < nextSample) return;
        nextSample = now + interval;
        try
        {
            var sample = new Sample(source, source.Read(now));
            Interlocked.Exchange(ref pending, sample);
            wake.Set();
        }
        catch (Exception e)
        {
            if (sampleReported) return;
            sampleReported = true;
            Volatile.Write(ref sampleFailure, e.GetType().Name);
        }
    }

    void Run()
    {
        try
        {
            long checkAt = 0, seq = 0, heartbeat = 0;
            bool firstPlayer = true, writeReported = false, firstMap = true;
            Trace("worker_ready");
            CompanionReader bindings = null;
            CompanionReader.Player published = null;
            while (true)
            {
                long now = Stopwatch.GetTimestamp();
                if (now >= checkAt)
                {
                    checkAt = now + Stopwatch.Frequency;
                    if (!Visible())
                    {
                        Volatile.Write(ref reader, null);
                        Interlocked.Exchange(ref pending, null);
                        ResetItems(0);
                        published = null;
                        heartbeat = 0;
                    }
                    else if (reader == null)
                    {
                        if (bindings == null)
                        {
                            var assembly = AppDomain.CurrentDomain.GetAssemblies()
                                .FirstOrDefault(a => a.GetName().Name == "TazUO");
                            if (assembly != null) {
                                bindings = new CompanionReader(assembly);
                                Trace("model_ready");
                                Trace(bindings.ItemActionsAvailable ? "item_controls_ready" : "item_controls_unavailable");
                            }
                        }
                        Volatile.Write(ref reader, bindings);
                    }
                }
                string error = Interlocked.Exchange(ref sampleFailure, null);
                if (error != null) Trace("sample_failed " + error);
                var sample = Interlocked.Exchange(ref pending, null);
                // Avoid rewriting a stationary character's full journal and skills
                // five times a second. Changed vitals still publish immediately.
                bool current = sample != null && sample.Source == reader;
                bool reply = current && ProcessItem(sample, now);
                if (current && (reply || now >= heartbeat || sample.Player != published))
                {
                    try
                    {
                        Publish(sample.Player, ++seq, now, sample.Source.ItemActionsAvailable);
                        if (firstPlayer && sample.Player != null) { firstPlayer = false; Trace("player_published"); }
                        if (firstMap && sample.Player?.Png != null && relativePath != null) {
                            firstMap = false;
                            Trace("map_ready");
                        }
                        published = sample.Player;
                        heartbeat = now + Stopwatch.Frequency - interval / 2;
                    }
                    catch (Exception e) {
                        if (!writeReported) Trace("publish_failed " + e.GetType().Name);
                        writeReported = true;
                    }
                }
                long remaining = checkAt - Stopwatch.GetTimestamp();
                if (remaining > 0) wake.WaitOne((int)Math.Clamp(remaining * 1000 / Stopwatch.Frequency, 1, 1000));
            }
        }
        catch (Exception e) {
            Volatile.Write(ref reader, null);
            Trace("worker_stopped " + e.GetType().Name);
        }
    }

    bool Visible()
    {
        try
        {
            if (!File.Exists(marker)) return false;
            using var stream = new FileStream(marker, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            if (stream.Length != session.Length) return false;
            Span<byte> markerBytes = stackalloc byte[32];
            stream.ReadExactly(markerBytes);
            for (int i = 0; i < markerBytes.Length; i++)
                if (markerBytes[i] != session[i]) return false;
            return true;
        }
        catch { return false; }
    }

    void Publish(CompanionReader.Player p, long seq, long now, bool itemActions)
    {
        byte[] bytes;
        var sent = p?.Inventory;
        if (p == null)
        {
            lastPng = null;
            bytes = JsonSerializer.SerializeToUtf8Bytes(new { v = 1, session, seq, inGame = false });
        }
        else
        {
            string mapPath = CompletedMap(p.Png, now);
            byte[] Encode(CompanionReader.Inventory inventory) => JsonSerializer.SerializeToUtf8Bytes(new
            {
                v = 1, session, seq, inGame = true, playerId = p.Id, name = p.Name,
                hits = p.Hits, hitsMax = p.HitsMax, stamina = p.Stamina, staminaMax = p.StaminaMax,
                mana = p.Mana, manaMax = p.ManaMax, weight = p.Weight, weightMax = p.WeightMax,
                gold = p.Gold, x = p.X, y = p.Y, map = p.Map, mapPath,
                skills = p.Skills, buffs = p.Buffs, journal = p.Journal, inventory, itemActions, itemResult = receipt
            });
            bytes = Encode(p.Inventory);
            // Highly escaped journal, skill and item text can exceed the reader's
            // limit even though each collection is bounded. Trim only the tail
            // (parents always precede their children), never interrupt vitals.
            if (bytes.Length > 128 * 1024 && p.Inventory is { } full)
            {
                byte[] baseFrame = Encode(null);
                // The envelope needs <128 bytes, an item <208 fixed bytes
                // plus at most six JSON bytes per UTF-16 code unit of its label.
                int room = 128 * 1024 - baseFrame.Length - 128, keep = 0;
                foreach (var row in full.items)
                {
                    room -= 208 + 6 * row.name.Length;
                    if (room < 0) break;
                    keep++;
                }
                sent = full with { items = full.items[..keep], partial = true,
                    revision = full.revision + keep + 1 };
                bytes = Encode(sent);
                if (bytes.Length > 128 * 1024) { bytes = baseFrame; sent = null; }
            }
        }
        if (bytes.Length > 128 * 1024) throw new InvalidDataException();
        string temp = file + "." + session + ".tmp";
        try
        {
            File.WriteAllBytes(temp, bytes);
            File.Move(temp, file, overwrite: true);
            RememberBag(sent, seq, now);
        }
        finally { if (File.Exists(temp)) File.Delete(temp); }
    }

    // The client publishes its cache key before it finishes writing the PNG.
    // Check the signature and final IEND on this worker, never call GenerateMapPng.
    string lastPng, relativePath;
    long nextPngCheck;
    string CompletedMap(string path, long now)
    {
        if (path == null) { lastPng = null; return null; }
        if (path == lastPng && now < nextPngCheck) return relativePath;
        lastPng = path;
        relativePath = null;
        nextPngCheck = now + Stopwatch.Frequency * 2;
        try
        {
            using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            if (stream.Length < 45) return null;
            Span<byte> scratch = stackalloc byte[12];
            stream.ReadExactly(scratch[..8]);
            if (!scratch[..8].SequenceEqual(new byte[] { 137, 80, 78, 71, 13, 10, 26, 10 })) return null;
            stream.Seek(-12, SeekOrigin.End);
            stream.ReadExactly(scratch);
            if (!scratch.SequenceEqual(new byte[] { 0, 0, 0, 0, 73, 69, 78, 68, 174, 66, 96, 130 })) return null;
            relativePath = "Data/Client/" + Path.GetFileName(path);
        }
        catch { } // An absent or partially written map leaves coordinates available.
        return relativePath;
    }
}
