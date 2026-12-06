using System.Collections;
using System.Diagnostics;
using System.Globalization;
using System.Reflection;

namespace Memento;

// Read the active TazUO 5.2.0 instance in its own load context. Accessors are
// bound once on the worker. Only Update reads the live game collections, and
// immutable strings and copied rows are the only data passed to the publisher.
internal sealed partial class CompanionReader
{
    internal sealed record Skill(int id, string name, decimal @base, decimal value, decimal cap, decimal? gain);
    internal sealed record Buff(int id, string name);
    internal sealed record Line(string name, string text, string time);
    internal sealed record Player(uint Id, string Name, int Hits, int HitsMax,
        int Stamina, int StaminaMax, int Mana, int ManaMax, int Weight, int WeightMax,
        uint Gold, int X, int Y, int Map, string Png, Skill[] Skills, Buff[] Buffs, Line[] Journal, Inventory Inventory);

    sealed class Members
    {
        readonly Dictionary<string, Func<object, object>> getters = new(StringComparer.Ordinal);
        internal Members(Type type, params string[] names)
        {
            const BindingFlags flags = BindingFlags.Instance | BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
            foreach (var name in names)
            {
                if (type.GetField(name, flags) is FieldInfo field) getters.Add(name, field.GetValue);
                else if (type.GetProperty(name, flags) is PropertyInfo property) getters.Add(name, property.GetValue);
                else throw new MissingMemberException(type.FullName, name);
            }
        }
        internal object Get(object owner, string name) => getters[name](owner);
        internal int Number(object owner, string name) => Convert.ToInt32(Get(owner, name));
        internal string Text(object owner, string name, int max)
        {
            string value = Get(owner, name) as string ?? "";
            if (value.Length <= max) return value;
            return value[..(char.IsHighSurrogate(value[max - 1]) ? max - 1 : max)];
        }
    }

    readonly Members world, player, skill, buff, journal, line, map;
    readonly InventorySource inventorySource;
    readonly ItemActions itemActions;
    WeakReference<object> inventoryOwner;
    Inventory inventory;
    uint playerId;
    long nextDetails;
    DateTime journalFloor;
    Skill[] skills = [];
    Buff[] buffs = [];
    Line[] lines = [];
    string png;

    internal CompanionReader(Assembly client)
    {
        Type Game(string name) => client.GetType("ClassicUO.Game." + name, throwOnError: true);
        world = new(Game("World"), "Instance", "InGame", "Player", "MapIndex");
        player = new(Game("GameObjects.PlayerMobile"), "Serial", "Name", "Hits", "HitsMax", "Stamina",
            "StaminaMax", "Mana", "ManaMax", "Weight", "WeightMax", "Gold", "X", "Y", "Skills", "BuffIcons");
        skill = new(Game("Data.Skill"), "Index", "Name", "BaseFixed", "ValueFixed", "CapFixed", "BaseFixedAtLogin", "HasLoginBaseline");
        buff = new(Game("Data.BuffIcon"), "Type", "Title");
        journal = new(Game("Managers.JournalManager"), "Entries");
        line = new(Game("Managers.JournalEntry"), "Name", "Text", "Time");
        map = new(Game("Map.Map"), "_mapPngLock", "_mapPngCache");
        // An unavailable item model must not disable the other pages.
        try { inventorySource = new InventorySource(Game); } catch { inventorySource = null; }
        // A client with a different input API can still expose the read-only list.
        try { if (inventorySource != null) itemActions = new ItemActions(client); } catch { itemActions = null; }
    }

    int lastMap = -1;
    internal Player Read(long now)
    {
        object current = world.Get(null, "Instance");
        object p = current != null && (bool)world.Get(current, "InGame") ? world.Get(current, "Player") : null;
        uint id = p == null ? 0 : (uint)player.Get(p, "Serial");
        if (id != playerId || (p != null && !SamePlayer(p)))
        {
            // TazUO keeps its static journal across characters. Include entries
            // that arrived since the last slow sample in the history cutoff.
            if (playerId != 0 && journal.Get(null, "Entries") is IList { Count: > 0 } history)
                journalFloor = (DateTime)line.Get(history[history.Count - 1], "Time");
            playerId = id;
            inventoryOwner = p == null ? null : new WeakReference<object>(p);
            nextDetails = 0;
            skills = []; buffs = []; lines = []; png = null; inventory = null;
        }
        if (p == null || id == 0) return null;
        int facet = world.Number(current, "MapIndex");
        if (facet < 0) return null;
        if (now >= nextDetails || facet != lastMap)
        {
            lastMap = facet;
            nextDetails = now + Stopwatch.Frequency;
            skills = ReadSkills(p);
            buffs = ReadBuffs(p);
            lines = ReadJournal();
            png = MapPath(facet);
            try { inventory = inventorySource?.Read(current, p, id, inventory); }
            catch { inventory = null; } // Never continue showing an old bag after a read error.
        }
        int N(string name) => player.Number(p, name);
        return new Player(id, player.Text(p, "Name", 64), N("Hits"), N("HitsMax"), N("Stamina"),
            N("StaminaMax"), N("Mana"), N("ManaMax"), N("Weight"), N("WeightMax"),
            (uint)player.Get(p, "Gold"), N("X"), N("Y"), facet, png, skills, buffs, lines, inventory);
    }

    Skill[] ReadSkills(object p)
    {
        if (player.Get(p, "Skills") is not Array values) return [];
        var output = new List<Skill>(Math.Min(values.Length, 100));
        for (int i = 0; i < Math.Min(values.Length, 100); i++)
        {
            object entry = values.GetValue(i);
            if (entry == null) continue;
            bool baseline = (bool)skill.Get(entry, "HasLoginBaseline");
            int raw = skill.Number(entry, "BaseFixed"), value = skill.Number(entry, "ValueFixed"), cap = skill.Number(entry, "CapFixed");
            // A single update can precede the full list. Do not invent a login
            // baseline for it, or display the uninitialized zero-filled array.
            if (!baseline && raw == 0 && value == 0 && cap == 0) continue;
            decimal? gain = baseline ? (raw - skill.Number(entry, "BaseFixedAtLogin")) / 10m : null;
            output.Add(new Skill(skill.Number(entry, "Index"), skill.Text(entry, "Name", 42),
                raw / 10m, value / 10m, cap / 10m, gain));
        }
        return output.ToArray();
    }

    Buff[] ReadBuffs(object p)
    {
        if (player.Get(p, "BuffIcons") is not IDictionary icons || icons.Count == 0) return [];
        var rows = new List<Buff>(Math.Min(24, icons.Count));
        foreach (object icon in icons.Values)
        {
            if (icon == null) continue;
            object type = buff.Get(icon, "Type");
            string title = buff.Text(icon, "Title", 64);
            rows.Add(new Buff(Convert.ToInt32(type), string.IsNullOrWhiteSpace(title) ? type.ToString() : title));
            if (rows.Count == 24) break;
        }
        return rows.ToArray();
    }

    Line[] ReadJournal()
    {
        if (journal.Get(null, "Entries") is not IList entries || entries.Count == 0) return [];
        // Deque recycles old entry objects. Copy the last rows, never enqueue
        // entry references, and discard the previous player's history.
        int end = entries.Count;
        var rows = new List<Line>(Math.Min(end, 32));
        for (int i = Math.Max(0, end - 32); i < end; i++)
        {
            var entry = entries[i];
            var time = (DateTime)line.Get(entry, "Time");
            if (time <= journalFloor) continue;
            rows.Add(new Line(line.Text(entry, "Name", 44), line.Text(entry, "Text", 256),
                time.ToString("HH:mm:ss", CultureInfo.InvariantCulture)));
        }
        return rows.ToArray();
    }

    string MapPath(int facet)
    {
        object gate = map.Get(null, "_mapPngLock");
        // Map generation holds this lock while hashing, rasterizing and writing.
        // On contention show coordinates and try again on the next slow sample.
        if (gate == null || !Monitor.TryEnter(gate)) return null;
        try
        {
            if (map.Get(null, "_mapPngCache") is not Dictionary<string, string> cache) return null;
            string prefix = "map" + facet.ToString(CultureInfo.InvariantCulture) + "_";
            foreach (string path in cache.Values)
            {
                string name = Path.GetFileName(path);
                if (name?.Length != prefix.Length + 32 + 4 || !name.StartsWith(prefix, StringComparison.Ordinal) ||
                    !name.EndsWith(".png", StringComparison.Ordinal)) continue;
                if (name.AsSpan(prefix.Length, 32).IndexOfAnyExcept("0123456789abcdef") < 0) return path;
            }
        }
        catch { } // A simultaneous client cache clear is harmless.
        finally { Monitor.Exit(gate); }
        return null;
    }
}
