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
    Set(world, "Player", null);
    var logout = Await(m => !m.GetProperty("inGame").GetBoolean(), "No logout");
    Check(!logout.TryGetProperty("name", out _) && !logout.TryGetProperty("journal", out _), "Stale character data after logout");
    Set(player, "Serial", 321);
    Set(world, "Player", player);
    var relog = Await(m => m.GetProperty("inGame").GetBoolean(), "No relog");
    Check(relog.GetProperty("journal").GetArrayLength() == 0, "Journal leaked between characters");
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
    Console.WriteLine($"COMPANION_PROBE_OK real_tazuo=true hz={hz} visibility=true skills=true buffs=true journal=true map=true relog=true");
}
finally { dir.Delete(true); }
