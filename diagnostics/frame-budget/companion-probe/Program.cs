using System.Collections;
using System.Diagnostics;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Runtime.Loader;
using System.Text.Json;
using Memento;

// Exercise real TazUO model types and the startup/update boundary without
// starting a renderer, sending packets, or reading a user's client or saves.
string folder = Path.GetFullPath(args.Length == 0 ? "runtime-work/music-fixture/original" : args[0]);
int hz = args.Length > 1 ? int.Parse(args[1]) : 5;
if (hz is not (2 or 5)) throw new ArgumentException("fixture-folder [2|5]");
AssemblyLoadContext.Default.Resolving += (_, name) =>
{
    string file = Path.Combine(folder, name.Name + ".dll");
    return File.Exists(file) ? AssemblyLoadContext.Default.LoadFromAssemblyPath(file) : null;
};
var assembly = AssemblyLoadContext.Default.LoadFromAssemblyPath(Path.Combine(folder, "TazUO.dll"));
Type Game(string suffix) => assembly.GetType("ClassicUO.Game." + suffix, true)!;
const BindingFlags All = BindingFlags.Static | BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
FieldInfo Find(Type type, string name)
{
    for (var t = type; t != null; t = t.BaseType)
        if ((t.GetField(name, All) ?? t.GetField("<" + name + ">k__BackingField", All)) is FieldInfo field) return field;
    throw new MissingFieldException(type.FullName, name);
}
void Set(object target, string name, object value)
{
    var field = Find(target as Type ?? target.GetType(), name);
    if (value is int && field.FieldType != typeof(int)) value = Convert.ChangeType(value, field.FieldType);
    field.SetValue(target is Type ? null : target, value);
}
void Check(bool condition, string why) { if (!condition) throw new Exception(why); }
void Tick() => FrameBudget.End(FrameBudget.Update, FrameBudget.Begin(FrameBudget.Update));
var helper = typeof(FrameBudget).Assembly.GetType("Memento.CompanionReader", true)!;
_ = Activator.CreateInstance(helper, All, null, new object[] { assembly }, null);
object Blank(string name) => RuntimeHelpers.GetUninitializedObject(Game(name));
var world = Blank("World");
var player = Blank("GameObjects.PlayerMobile");
var map = Blank("Map.Map");
Set(Game("World"), "Instance", world);
Set(world, "Map", map);
Set(map, "Index", 1);
Set(player, "Serial", 123);
Set(player, "Name", "Ada");
Set(player, "hits", 61);
Set(player, "HitsMax", 100);
Set(player, "Stamina", 41);
Set(player, "StaminaMax", 85);
Set(player, "Mana", 12);
Set(player, "ManaMax", 24);
Set(player, "Gold", 4096);
Set(player, "Weight", 121);
Set(player, "WeightMax", 375);
Set(player, "X", 1510);
Set(player, "Y", 209);
var skills = Array.CreateInstance(Game("Data.Skill"), 3);
for (int i = 0; i < skills.Length; i++)
{
    var skill = Blank("Data.Skill");
    Set(skill, "Index", i);
    Set(skill, "Name", "Skill " + i);
    if (i == 0)
    {
        Set(skill, "BaseFixed", 553);
        Set(skill, "ValueFixed", 573);
        Set(skill, "BaseFixedAtLogin", 557);
        Set(skill, "HasLoginBaseline", true);
        Set(skill, "CapFixed", 1000);
    }
    if (i == 1) Set(skill, "CapFixed", 1200);
    skills.SetValue(skill, i);
}
Set(player, "Skills", skills);
var icons = (IDictionary)Activator.CreateInstance(Find(player.GetType(), "_buffIcons").FieldType)!;
var buff = Blank("Data.BuffIcon");
var type = Enum.ToObject(Game("Data.BuffIconType"), 1005);
Set(buff, "Title", "Night Sight"); Set(buff, "Type", type); icons.Add(type, buff);
Set(player, "_buffIcons", icons);
var journal = (IList)Game("Managers.JournalManager").GetProperty("Entries", All)!.GetValue(null)!;
for (int i = 0; i < 35; i++)
{
    var row = Blank("Managers.JournalEntry");
    Set(row, "Name", "NPC");
    Set(row, "Text", "Entry " + i);
    Set(row, "Time", new DateTime(2026, 1, 1, 3, 15, i));
    journal.Add(row);
}

// Use the game's own item nodes, layers, tooltip cache and tile definitions.
// No server queries or game initialization are required to populate this fixture.
object Item(int id, int parent, int graphic, int slot = 0, string name = "", int amount = 1)
{
    object n = Blank("GameObjects.Item");
    Set(n, "Serial", id);
    Set(n, "Container", parent);
    Set(n, "graphic", graphic);
    Set(n, "Layer", Enum.ToObject(Game("Data.Layer"), slot));
    Set(n, "Name", name);
    Set(n, "Amount", amount);
    return n;
}
void Contents(object owner, params object[] values)
{
    Set(owner, "Items", values.FirstOrDefault());
    for (int i = 0; i < values.Length; i++)
        Set(values[i], "Next", i + 1 < values.Length ? values[i + 1] : null);
}
const int packId = 0x40000002;
var pack = Item(packId, 123, 7, 21);
var cloak = Item(packId + 1, 123, 2, 20, "Plain cloak");
Set(cloak, "CustomName", "Travel cloak");
var bank = Item(packId + 2, 123, 7, 29);
Contents(bank, Item(packId + 3, packId + 2, 1, name: "Bank contents"));
var rolls = Item(packId + 4, packId, 1, amount: 42);
Set(rolls, "hue", 1140);
var purse = Item(packId + 5, packId, 7, name: "Purse");
var berries = Item(packId + 6, packId + 5, 3, amount: 3);
var bag = Item(packId + 7, packId, 7);
var removed = Item(packId + 8, packId, 1, name: "Removed");
Set(removed, "IsDestroyed", true);
Contents(player, cloak, pack, bank);
Contents(pack, purse, bag, rolls, removed);
Contents(purse, berries);
var opl = Blank("Managers.ObjectPropertiesListManager");
var properties = (IDictionary)Activator.CreateInstance(Find(opl.GetType(), "_itemsProperties").FieldType)!;
var cached = Blank("Managers.ItemProperty");
Set(cached, "Name", "<basefont color=#aa3344>42 Bandages</basefont>\nUnused detail");
properties.Add((uint)packId + 4, cached);
Set(opl, "_itemsProperties", properties);
Set(world, "OPL", opl);
var tileType = Game("GameObjects.Item").GetProperty("ItemData", All)!.PropertyType.GetElementType()!;
var tileLoader = tileType.Assembly.GetType("ClassicUO.Assets.TileDataLoader", true)!;
var definitions = Array.CreateInstance(tileType, 8);
void Tile(int graphic, string name, bool container = false)
{
    object tile = Activator.CreateInstance(tileType)!;
    Set(tile, "Name", name);
    if (container) Set(tile, "Flags", Enum.Parse(Find(tileType, "Flags").FieldType, "Container"));
    definitions.SetValue(tile, graphic);
}
Tile(3, "berr%ies/y%");
Tile(7, "satchel", true);
Set(tileLoader, "_staticData", definitions);

// Use the pinned client's real action methods and in-memory send buffer. The
// simulated connection below never opens a socket, stream or network worker.
object Get(object obj, string name) => Find(obj as Type ?? obj.GetType(), name).GetValue(obj is Type ? null : obj)!;
Type ClientType(string name) => assembly.GetType("ClassicUO." + name, true)!;
object hold = null!, target = null!, wire = null!, simulatedSocket = null!;
var hat = Item(packId + 9, packId, 4, name: "Hat");
void SetupItemClient()
{
    var items = (IDictionary)Activator.CreateInstance(Find(world.GetType(), "Items").FieldType)!;
    foreach (object item in new[] { pack, cloak, bank, rolls, purse, bag, berries, removed, hat })
        items[Get(item, "Serial")] = item;
    Set(world, "Items", items);
    var mobiles = (IDictionary)Activator.CreateInstance(Find(world.GetType(), "Mobiles").FieldType)!;
    mobiles[(uint)123] = player;
    Set(world, "Mobiles", mobiles);
    target = Blank("Managers.TargetManager");
    Set(world, "TargetManager", target);
    var profile = RuntimeHelpers.GetUninitializedObject(ClientType("Configuration.Profile"));
    Set(profile, "MoveMultiObjectDelay", 1000);
    Set(ClientType("Configuration.ProfileManager"), "CurrentProfile", profile);
    hold = Blank("ItemHold");
    var cursor = Blank("GameCursor");
    Set(cursor, "ItemHold", hold);
    var uo = RuntimeHelpers.GetUninitializedObject(ClientType("UltimaOnline"));
    Set(uo, "GameCursor", cursor);
    var controller = RuntimeHelpers.GetUninitializedObject(ClientType("GameController"));
    GC.SuppressFinalize(controller);
    Set(controller, "UO", uo);
    Set(ClientType("Client"), "Game", controller);
    var files = RuntimeHelpers.GetUninitializedObject(Find(uo.GetType(), "FileManager").FieldType);
    Set(files, "TileData", RuntimeHelpers.GetUninitializedObject(tileLoader));
    Set(uo, "FileManager", files);
    void Define(int graphic, string flag, int layer = 0)
    {
        var tile = Activator.CreateInstance(tileType)!;
        Set(tile, "Flags", Enum.Parse(Find(tileType, "Flags").FieldType, flag));
        Set(tile, "Layer", layer);
        definitions.SetValue(tile, graphic);
    }
    Define(1, "Generic"); // Stackable
    Define(2, "Wearable", 20);
    Define(4, "Wearable", 6);

    var clientType = ClientType("Network.AsyncNetClient");
    var client = Get(clientType, "Socket");
    wire = Get(client, "_sendStream");
    var tcp = (System.Net.Sockets.TcpClient)RuntimeHelpers.GetUninitializedObject(typeof(System.Net.Sockets.TcpClient));
    GC.SuppressFinalize(tcp);
    var socket = (System.Net.Sockets.Socket)RuntimeHelpers.GetUninitializedObject(typeof(System.Net.Sockets.Socket));
    GC.SuppressFinalize(socket);
    simulatedSocket = socket;
    Set(socket, "_isConnected", true);
    tcp.Client = socket;
    Set(Get(client, "_socket"), "_socket", tcp);
    var tables = ClientType("Network.PacketsTable");
    var version = Enum.ToObject(Find(uo.GetType(), "Version").FieldType, 0x07000F01);
    Set(uo, "Version", version);
    Set(clientType, "PacketsTable", Activator.CreateInstance(tables, All, null, new[] { version }, null));
}
byte[] Outgoing()
{
    int count = (int)Get(wire, "Length");
    var bytes = ((byte[])Get(wire, "_buffer"))[..count];
    wire.GetType().GetMethod("Clear", All)!.Invoke(wire, null);
    return bytes;
}

var dir = Directory.CreateTempSubdirectory("memento-companion-");
string file = Path.Combine(dir.FullName, "companion.json");
string visible = Path.Combine(dir.FullName, "companion.visible");
string token = Guid.NewGuid().ToString("N");
string png = Path.Combine(dir.FullName, "map1_" + token + ".png");
var cache = (IDictionary)Find(map.GetType(), "_mapPngCache").GetValue(null)!;
cache["map1.mul"] = png;
JsonElement Latest()
{
    byte[] data = File.ReadAllBytes(file);
    Check(data.Length <= 128 * 1024 && data[0] == '{', "Size limit or BOM");
    using var parsed = JsonDocument.Parse(data);
    return parsed.RootElement.Clone();
}
JsonElement Await(Func<JsonElement, bool> test, string why)
{
    var time = Stopwatch.StartNew();
    while (time.ElapsedMilliseconds < 5000)
    {
        Tick();
        if (File.Exists(file) && Latest() is var message && test(message)) return message;
        Thread.Sleep(20);
    }
    throw new TimeoutException(why + (File.Exists(file) ? " (last seq " + Latest().GetProperty("seq") + ")" : " (no publication)"));
}
try
{
    SetupItemClient();
    Environment.SetEnvironmentVariable("MEMENTO_COMPANION_FILE", file);
    Environment.SetEnvironmentVariable("MEMENTO_COMPANION_SESSION", "invalid");
    Environment.SetEnvironmentVariable("MEMENTO_COMPANION_HZ", hz.ToString());
    FrameBudget.Announce(); Tick();
    var active = Find(typeof(FrameBudget), "companion");
    Check(active.GetValue(null) == null, "Bad session started the worker");
    Environment.SetEnvironmentVariable("MEMENTO_COMPANION_SESSION", token);
    FrameBudget.Announce();
    object producer = active.GetValue(null) ?? throw new Exception("Missing worker");
    Check((long)Find(producer.GetType(), "interval").GetValue(producer)! == Stopwatch.Frequency / hz, "Wrong rate cap");
    Thread.Sleep(120); Tick(); Thread.Sleep(120);
    Check(!File.Exists(file), "Hidden companion wrote a file");
    File.WriteAllText(visible, Guid.NewGuid().ToString("N"));
    Thread.Sleep(1100); Tick(); Thread.Sleep(100);
    Check(!File.Exists(file), "Another session's marker enabled capture");
    File.WriteAllText(visible, token);
    var idle = Await(m => !m.GetProperty("inGame").GetBoolean(), "No logged out heartbeat");
    Check(idle.GetProperty("session").GetString() == token && idle.GetProperty("v").GetInt32() == 1, "Bad envelope");
    File.WriteAllBytes(png, new byte[80]);
    Set(world, "Player", player);
    var live = Await(m => m.GetProperty("inGame").GetBoolean(), "No world snapshot");
    Check(live.GetProperty("playerId").GetUInt32() == 123 && live.GetProperty("name").GetString() == "Ada" &&
        live.GetProperty("hits").GetInt32() == 61 && live.GetProperty("staminaMax").GetInt32() == 85 &&
        live.GetProperty("weightMax").GetInt32() == 375 && live.GetProperty("mana").GetInt32() == 12 &&
        live.GetProperty("gold").GetInt32() == 4096 && live.GetProperty("map").GetInt32() == 1 &&
        live.GetProperty("x").GetInt32() == 1510 && live.GetProperty("y").GetInt32() == 209, "Wrong stats");
    JsonElement Bag(JsonElement m) => m.GetProperty("inventory");
    JsonElement Items(JsonElement m) => Bag(m).GetProperty("items");
    Check(Bag(live).ValueKind == JsonValueKind.Object, "Missing TazUO inventory model");
    var inv = Bag(live);
    var contents = Items(live);
    Check(inv.GetProperty("packId").GetUInt32() == packId && inv.GetProperty("loaded").GetBoolean()
        && !inv.GetProperty("partial").GetBoolean(), "Incorrect pack discovery");
    Check(contents.GetArrayLength() == 5 && contents[0].GetProperty("layer").GetString() == "Cloak"
        && contents[0].GetProperty("name").GetString() == "Travel cloak"
        && contents[0].GetProperty("parent").GetUInt32() == 123, "Equipment or bank filtering");
    Check(contents[1].GetProperty("bag").GetBoolean() && contents[1].GetProperty("loaded").GetBoolean()
        && contents[2].GetProperty("bag").GetBoolean() && !contents[2].GetProperty("loaded").GetBoolean()
        && contents[2].GetProperty("name").GetString() == "satchel", "Unseen bag or tile metadata");
    Check(contents[3].GetProperty("amount").GetInt32() == 42 && contents[3].GetProperty("hue").GetInt32() == 1140
        && contents[3].GetProperty("graphic").GetInt32() == 1 && contents[3].GetProperty("name").GetString() == "Bandages"
        && contents[4].GetProperty("parent").GetUInt32() == packId + 5
        && contents[4].GetProperty("name").GetString() == "berries", "Cached item label or nested items");
    var rows = live.GetProperty("skills");
    Check(rows.GetArrayLength() == 2 && rows[0].GetProperty("base").GetDecimal() == 55.3m &&
        rows[0].GetProperty("value").GetDecimal() == 57.3m && rows[0].GetProperty("gain").GetDecimal() == -0.4m &&
        rows[1].GetProperty("gain").ValueKind == JsonValueKind.Null, "Skill sync/baseline error");
    Check(live.GetProperty("buffs")[0].GetProperty("name").GetString() == "Night Sight", "Missing buff");
    var lines = live.GetProperty("journal");
    Check(lines.GetArrayLength() == 32 && lines[0].GetProperty("text").GetString() == "Entry 3" &&
        lines[31].GetProperty("time").GetString() == "03:15:34", "Unexpected journal order");
    Check(live.GetProperty("mapPath").ValueKind == JsonValueKind.Null, "Partial PNG accepted");
    Set(player, "hits", 72);
    Await(m => m.GetProperty("hits").GetInt32() == 72, "Vitals did not update");
    File.WriteAllBytes(png, Convert.FromBase64String("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII="));
    Await(m => m.GetProperty("mapPath").GetString() == "Data/Client/" + Path.GetFileName(png), "Completed PNG missing");
    long revision = inv.GetProperty("revision").GetInt64();
    Check(Bag(Latest()).GetProperty("revision").GetInt64() == revision, "Unchanged bag invalidated during movement");
    Set(berries, "Amount", 1); Set(bag, "Opened", true);
    var updated = Await(m => Bag(m).GetProperty("revision").GetInt64() > revision, "Inventory did not refresh");
    Check(Items(updated)[4].GetProperty("name").GetString() == "berry"
        && Items(updated)[2].GetProperty("loaded").GetBoolean(), "Amount or open state stale");
    Set(berries, "Next", berries);
    var cycle = Await(m => Bag(m).GetProperty("partial").GetBoolean(), "Linked item cycle not bounded");
    Check(Items(cycle).GetArrayLength() == 5, "Cycle duplicated a row");
    Set(berries, "Next", null);
    // Publish requests via the same atomic handoff as Android. Only TazUO
    // writes to its outgoing buffer. Recording the bytes here verifies actual
    // client dispatch, stack sizes and destinations without a game server.
    string itemFile = Path.Combine(dir.FullName, "companion.item.json");
    long ticket = 0;
    string Request(string action, uint item, uint destination = 0, int amount = 1,
        string session = null, uint playerId = 123, long? seq = null, long? revision = null)
    {
        var frame = Latest();
        return JsonSerializer.Serialize(new
        {
            v = 1, session = session ?? token, seq = seq ?? frame.GetProperty("seq").GetInt64(),
            id = ++ticket, playerId, revision = revision ?? Bag(frame).GetProperty("revision").GetInt64(),
            itemId = item, action, destination, amount
        });
    }
    void WriteRequest(string text)
    {
        File.WriteAllText(itemFile + ".new", text);
        File.Move(itemFile + ".new", itemFile);
    }
    void Expect(string text, string expected, string bytes = "")
    {
        WriteRequest(text);
        Receipt(expected, bytes);
    }
    void Receipt(string expected, string bytes = "")
    {
        var frame = Await(m => m.TryGetProperty("itemResult", out var result)
            && result.ValueKind == JsonValueKind.Object && result.GetProperty("id").GetInt64() == ticket,
            "No item response for request " + ticket);
        string status = frame.GetProperty("itemResult").GetProperty("status").GetString();
        string actual = Convert.ToHexString(Outgoing());
        Check(status == expected && actual == bytes,
            $"Request {ticket}: expected {expected} ({bytes}), got {status} ({actual})");
        Check(!File.Exists(itemFile), "Acknowledged an unclaimed request");
    }
    void Ignore(string text)
    {
        WriteRequest(text);
        Await(_ => !File.Exists(itemFile), "Worker did not claim ignored request");
        long seq = Latest().GetProperty("seq").GetInt64();
        Await(m => m.GetProperty("seq").GetInt64() > seq, "Feed stalled after ignored request");
        Check(Outgoing().Length == 0, "Invalid, duplicate or foreign tap reached TazUO");
    }
    void HandOff()
    {
        // Let the next sampling interval elapse, then stop advancing the game
        // until the worker has claimed this tap. No game calls are legal yet.
        Thread.Sleep(1000 / hz + 30);
        WriteRequest(Request("use", packId + 4));
        Tick();
        var slot = Find(producer.GetType(), "dispatch");
        Check(SpinWait.SpinUntil(() => slot.GetValue(producer) != null, 2000), "Missing game-thread dispatch");
        Check(Outgoing().Length == 0, "Worker executed game input between frames");
    }
    var cooldown = Game("Managers.GlobalActionCooldown");
    void Ready() => Set(cooldown, "_nextActionTime", 0L);
    Contents(pack, purse, bag, rolls, hat);
    var controls = Await(m => Items(m).GetArrayLength() == 6, "Wearable never appeared");
    Check(controls.GetProperty("itemActions").GetBoolean(), "Supported client has no item controls");
    Check(Items(controls)[4].GetProperty("wearable").GetBoolean()
        && !Items(controls)[3].GetProperty("wearable").GetBoolean(), "Wrong wearability");
    string tap = Request("use", packId + 4);
    Expect(tap, "sent", "0640000006");
    Check((long)Get(cooldown, "_nextActionTime") > 0, "Native action cooldown missing");
    Ready();
    Ignore(tap);
    Ignore(Request("use", packId + 4, session: Guid.NewGuid().ToString("N")));
    Ignore(Request("use", packId + 4, playerId: 321));
    Ignore("{not-json");
    Ignore(Request("use", packId + 4).PadRight(1025));
    Ignore(Request("use", packId + 4).TrimEnd('}') + ",\"unknown\":1}");
    Expect(Request("use", packId + 4, seq: long.MaxValue), "expired");
    Expect(Request("use", packId + 4, revision: 1), "changed");
    Expect(Request("use", packId + 3), "invalid"); // Bank contents
    Expect(Request("move", packId + 4, packId + 2), "invalid"); // Bank destination
    Expect(Request("move", packId + 4, packId + 5, 43), "invalid"); // Overdraw
    Expect(Request("move", packId + 4, packId + 5, 0), "invalid");
    Expect(Request("equip", packId + 4), "invalid");
    Expect(Request("discard", packId + 4), "invalid");
    HandOff();
    Set(target, "IsTargeting", true);
    Receipt("busy");
    Set(target, "IsTargeting", false);
    Set(hold, "_enabled", true);
    Expect(Request("use", packId + 4), "busy");
    Set(hold, "_enabled", false);
    Set(Game("Managers.UIManager"), "IsModalOpen", true);
    Expect(Request("use", packId + 4), "busy");
    Set(Game("Managers.UIManager"), "IsModalOpen", false);
    // A reused serial cannot authorize an action through an old linked item.
    var index = (IDictionary)Get(world, "Items");
    index[(uint)packId + 4] = Item(packId + 4, packId, 1, amount: 42);
    Expect(Request("use", packId + 4), "changed");
    index[(uint)packId + 4] = rolls;
    Set(player, "_isDead", true);
    Expect(Request("move", packId + 4, packId + 5, 2), "blocked");
    Set(player, "_isDead", false);
    Set(simulatedSocket, "_isConnected", false);
    Expect(Request("use", packId + 4), "unavailable");
    Set(simulatedSocket, "_isConnected", true);
    HandOff();
    Thread.Sleep(580);
    Receipt("expired");
    HandOff();
    Set(rolls, "Amount", 41);
    Receipt("changed");
    Set(rolls, "Amount", 42);
    var restored = Await(m => Items(m)[3].GetProperty("amount").GetInt32() == 42,
        "Stack count did not recover");
    Check(restored.GetProperty("itemResult").GetProperty("id").GetInt64() == ticket, "Receipt vanished");
    Ready();
    Expect(Request("move", packId + 4, packId + 5, 5), "sent", "074000000600050840000006FFFFFFFF000040000007");
    Expect(Request("use", packId + 4), "busy"); // Game ticks have not advanced.
    Ready();
    var wornHat = Item(packId + 10, 123, 4, 6, "Worn hat");
    index[(uint)packId + 10] = wornHat;
    Contents(player, cloak, wornHat, pack, bank);
    Await(m => Items(m).GetArrayLength() == 7, "Missing occupied equipment slot");
    Expect(Request("equip", packId + 9), "blocked");
    Contents(player, cloak, pack, bank);
    index.Remove((uint)packId + 10);
    Await(m => Items(m).GetArrayLength() == 6, "Equipment slot did not clear");
    Expect(Request("equip", packId + 9), "sent", "074000000B0001134000000B060000007B");
    Ready();
    Expect(Request("unequip", packId + 1, packId), "sent", "074000000300010840000003FFFFFFFF000040000002");
    Ready();
    Expect(Request("use", packId + 5), "sent", "0640000007");
    Ready();
    // The Android destination picker excludes descendants. A forged request
    // must also be refused after checking the game's actual ownership chain.
    Set(bag, "Container", packId + 5);
    Contents(purse, berries, bag);
    Contents(pack, purse, rolls, hat);
    Await(m => Items(m).EnumerateArray().Any(r => r.GetProperty("id").GetUInt32() == packId + 7
        && r.GetProperty("parent").GetUInt32() == packId + 5), "Child bag did not move");
    Expect(Request("move", packId + 5, packId + 7), "invalid");
    Set(bag, "Container", packId);
    Contents(purse, berries);
    // A cold pack may exist before the server supplies its contents.
    Contents(pack);
    var cold = Await(m => !Bag(m).GetProperty("loaded").GetBoolean(), "Empty unseen bag still marked loaded");
    Check(Items(cold).GetArrayLength() == 1, "Removed items leaked into empty bag");
    Expect(Request("use", packId), "sent", "0640000002");
    Ready();
    // Saturate the frame with many Unicode labels and verify the 128 KiB
    // publication ceiling still leaves room for fresh vitals and valid rows.
    var crowded = Enumerable.Range(0, 250).Select(i => Item(packId + 100 + i, packId, 10,
        name: new string('界', 63) + "🎒", amount: ushort.MaxValue)).ToArray();
    Contents(pack, crowded);
    var full = Await(m => Items(m).GetArrayLength() == 192, "Missing inventory row cap");
    Check(Bag(full).GetProperty("partial").GetBoolean() && Items(full)[1].GetProperty("name").GetString()!.Length == 63,
        "Unbounded items or split surrogate");
    foreach (var row in journal)
    {
        Set(row!, "Text", new string('語', 256));
        Set(row!, "Name", new string('語', 44));
    }
    var bounded = Await(m => Items(m).GetArrayLength() < 192, "Large journal interrupted inventory publication");
    Check(Bag(bounded).GetProperty("partial").GetBoolean() && Items(bounded).GetArrayLength() > 24
        && bounded.GetProperty("hits").GetInt32() == 72, "Oversize fallback lost the character");
    var maxSkills = Array.CreateInstance(Game("Data.Skill"), 100);
    for (int i = 0; i < maxSkills.Length; i++)
    {
        var many = Blank("Data.Skill");
        Set(many, "Index", i); Set(many, "CapFixed", 1200);
        Set(many, "Name", new string('語', 42)); maxSkills.SetValue(many, i);
    }
    Set(player, "Skills", maxSkills);
    var maxIcons = (IDictionary)Activator.CreateInstance(Find(player.GetType(), "_buffIcons").FieldType)!;
    for (int i = 0; i < 24; i++)
    {
        var many = Blank("Data.BuffIcon");
        var key = Enum.ToObject(Game("Data.BuffIconType"), 1010 + i);
        Set(many, "Type", key); Set(many, "Title", new string('語', 64)); maxIcons.Add(key, many);
    }
    Set(player, "_buffIcons", maxIcons);
    var peak = Await(m => m.GetProperty("skills").GetArrayLength() == 100, "Peak frame stalled");
    Check(peak.GetProperty("journal").GetArrayLength() == 32 && peak.GetProperty("buffs").GetArrayLength() == 24
        && Items(peak).GetArrayLength() > 24 && Items(peak).GetArrayLength() < Items(bounded).GetArrayLength()
        && Bag(peak).GetProperty("revision").GetInt64() != Bag(bounded).GetProperty("revision").GetInt64(),
        "Prefix revision or existing pages lost during peak traffic");
    Expect(Request("use", packId + 100 + 190), "invalid"); // Outside the published prefix
    Set(player, "Skills", skills); Set(player, "_buffIcons", icons);
    Contents(pack, purse, bag, rolls);
    foreach (var row in journal) Set(row!, "Text", "Restored");
    using var held = new ManualResetEventSlim();
    using var release = new ManualResetEventSlim();
    var gate = Find(map.GetType(), "_mapPngLock").GetValue(null)!;
    var busy = Task.Run(() => { lock (gate) { held.Set(); release.Wait(6000); } });
    held.Wait();
    try
    {
        Set(map, "Index", 0);
        var changed = Await(m => m.GetProperty("map").GetInt32() == 0, "No facet switch");
        Check(!busy.IsCompleted, "Update blocked on PNG generation");
        Check(changed.GetProperty("mapPath").ValueKind == JsonValueKind.Null, "Carried map to new facet");
    }
    finally { release.Set(); busy.Wait(); }
    var late = Blank("Managers.JournalEntry");
    Set(late, "Text", "Last private line"); Set(late, "Time", new DateTime(2026, 1, 1, 3, 15, 40));
    journal.Add(late);
    Await(m => Items(m).GetArrayLength() == 5, "Missing restored inventory before logout");
    HandOff();
    Set(world, "Player", null);
    var logout = Await(m => !m.GetProperty("inGame").GetBoolean(), "No logout");
    Check(!logout.TryGetProperty("name", out _) && !logout.TryGetProperty("journal", out _)
        && !logout.TryGetProperty("inventory", out _), "Stale character data after logout");
    Check(Outgoing().Length == 0 && !logout.TryGetProperty("itemResult", out _), "Tap survived logout");
    Contents(player);
    Set(player, "Serial", 321);
    Set(world, "Player", player);
    var relog = Await(m => m.GetProperty("inGame").GetBoolean(), "No relog");
    Check(relog.GetProperty("itemResult").ValueKind == JsonValueKind.Null, "Receipt leaked between players");
    Check(relog.GetProperty("journal").GetArrayLength() == 0, "Journal leaked between characters");
    Check(Bag(relog).GetProperty("packId").GetUInt32() == 0 && Items(relog).GetArrayLength() == 0, "Bag leaked between characters");
    File.Delete(visible);
    Thread.Sleep(1150);
    long seq = Latest().GetProperty("seq").GetInt64();
    Tick(); Thread.Sleep(350); Tick(); Thread.Sleep(80);
    Check(Latest().GetProperty("seq").GetInt64() == seq, "Published while hidden");
    Set(player, "hits", 87);
    File.WriteAllText(visible, token);
    var resumed = Await(m => m.GetProperty("seq").GetInt64() > seq && m.GetProperty("hits").GetInt32() == 87, "No resume");
    Await(m => m.GetProperty("seq").GetInt64() > resumed.GetProperty("seq").GetInt64(), "No idle heartbeat");
    File.Delete(visible);
    Check(!Directory.EnumerateFiles(dir.FullName, "*.tmp").Any(), "Leaked staging file");
    Console.WriteLine($"COMPANION_PROBE_OK real_tazuo=true hz={hz} visibility=true skills=true buffs=true journal=true map=true relog=true inventory=true itemActions=true");
}
finally { dir.Delete(true); }
