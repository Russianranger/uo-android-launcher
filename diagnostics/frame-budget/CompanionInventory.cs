using System.Collections;
using System.Globalization;
using System.Reflection;

namespace Memento;

internal sealed partial class CompanionReader
{
    internal readonly record struct Row(uint id, uint parent, string name, int amount,
        int graphic, int hue, bool bag, bool loaded, string layer, bool wearable = false);
    internal sealed record Inventory(uint packId, bool loaded, bool partial, long revision, Row[] items);

    // Walk only the player's equipment and backpack linked lists. In particular
    // the world-wide item dictionary can contain other players' bags and banks.
    sealed class InventorySource
    {
        const int MaxRows = 192;
        const int MaxNodes = 256; // Also bounds destroyed, filtered or cyclic links.
        const int Backpack = 21;
        readonly Members link, item, world, opl, tooltip, tiles, tile;
        readonly Type itemType;
        long revision;

        internal InventorySource(Func<string, Type> game)
        {
            itemType = game("GameObjects.Item");
            link = new(game("LinkedObject"), "Next", "Items");
            item = new(itemType, "Serial", "IsDestroyed", "Container", "Layer", "Opened",
                "CustomName", "Name", "Amount", "Graphic", "Hue");
            world = new(game("World"), "OPL");
            opl = new(game("Managers.ObjectPropertiesListManager"), "_itemsProperties");
            tooltip = new(game("Managers.ItemProperty"), "Name");
            // Resolve the asset type through the loaded client's own reference.
            // StaticData and ItemData are ref returns; this is their backing array.
            var type = itemType.GetProperty("ItemData", BindingFlags.Instance | BindingFlags.Public |
                BindingFlags.NonPublic).PropertyType.GetElementType();
            tiles = new(type.Assembly.GetType("ClassicUO.Assets.TileDataLoader", true), "_staticData");
            tile = new(type, "IsContainer", "Name", "IsWearable", "IsStackable", "Layer");
        }

        int WearableSlot(object info)
        {
            if (info == null || !(bool)tile.Get(info, "IsWearable")) return 0;
            int slot = tile.Number(info, "Layer");
            return slot is > 0 and < 25 and not (11 or 15 or 16 or Backpack) ? slot : 0;
        }

        object Definition(int graphic)
        {
            var data = tiles.Get(null, "_staticData") as Array;
            return data != null && (uint)graphic < data.Length ? data.GetValue(graphic) : null;
        }

        internal int EquipSlot(Row row) => row.wearable ? WearableSlot(Definition(row.graphic)) : 0;
        internal bool CanSplit(Row row) => !row.bag && Definition(row.graphic) is { } info &&
            (bool)tile.Get(info, "IsStackable");

        internal Inventory Read(object current, object player, uint playerId, Inventory previous,
            Dictionary<uint, object> observedItems = null)
        {
            var list = world.Get(current, "OPL");
            var names = list == null ? null : opl.Get(list, "_itemsProperties") as IDictionary;
            var data = tiles.Get(null, "_staticData") as Array;
            var ids = new HashSet<uint> { playerId };
            var queue = new Queue<(uint parent, object first)>();
            var rows = new List<Row>(previous?.items.Length ?? 24);
            bool partial = false, loaded = false;
            uint packId = 0;
            int budget = MaxNodes;

            queue.Enqueue((playerId, link.Get(player, "Items")));
            // Breadth first so a large inner pouch cannot hide adjacent bags.
            while (queue.TryDequeue(out var branch))
            {
                for (object n = branch.first; n != null; n = link.Get(n, "Next"))
                {
                    if (budget-- == 0 || rows.Count == MaxRows)
                    {
                        partial = true;
                        queue.Clear();
                        break;
                    }
                    if (!itemType.IsInstanceOfType(n)) { partial = true; break; }
                    uint id = (uint)item.Get(n, "Serial");
                    if (id is 0 or uint.MaxValue || (bool)item.Get(n, "IsDestroyed")) continue;
                    if ((uint)item.Get(n, "Container") != branch.parent) { partial = true; continue; }
                    if (!ids.Add(id)) { partial = true; break; }
                    // Only populated during an explicit tap. References stay on the
                    // game thread and never enter the published inventory.
                    observedItems?.Add(id, n);

                    object first = link.Get(n, "Items");
                    bool observed = first != null || (bool)item.Get(n, "Opened");
                    bool equipped = branch.parent == playerId;
                    string layer = "";
                    if (equipped)
                    {
                        var slot = item.Get(n, "Layer");
                        int number = Convert.ToInt32(slot);
                        if (number == Backpack)
                        {
                            if (packId != 0) { partial = true; continue; }
                            packId = id;
                            loaded = observed;
                            if (first != null) queue.Enqueue((id, first));
                            continue;
                        }
                        // Skip hair, face, beard, invalid, shop and bank layers.
                        if (number is < 1 or > 25 or 11 or 15 or 16) continue;
                        layer = number switch { 1 => "One-handed", 2 => "Two-handed", _ => slot.ToString() };
                    }
                    int graphic = item.Number(n, "Graphic"), amount = Math.Max(1, item.Number(n, "Amount"));
                    var info = data != null && graphic < data.Length ? data.GetValue(graphic) : null;
                    bool bag = !equipped && (first != null || (info != null && (bool)tile.Get(info, "IsContainer")));
                    string name = Label(n, names?[id], info, graphic, amount);
                    rows.Add(new Row(id, branch.parent, name, amount, graphic, item.Number(n, "Hue"),
                        bag, bag && observed, layer, !equipped && !bag && amount == 1 && WearableSlot(info) != 0));
                    if (bag && first != null) queue.Enqueue((id, first));
                }
            }
            if (previous != null && previous.packId == packId && previous.loaded == loaded &&
                previous.partial == partial && rows.SequenceEqual(previous.items)) return previous;
            // Reserve the lower eight bits for a byte-limited prefix on the worker.
            revision += 256;
            return new Inventory(packId, loaded, partial, revision, rows.ToArray());
        }

        string Label(object n, object cached, object info, int graphic, int amount)
        {
            string label = Clean(item.Text(n, "CustomName", 192));
            if (label.Length == 0 && cached != null)
            {
                label = Clean(tooltip.Text(cached, "Name", 192));
                int space = label.IndexOf(' ');
                if (space > 0 && amount > 1 && int.TryParse(label.AsSpan(0, space),
                    NumberStyles.Integer | NumberStyles.AllowThousands, CultureInfo.InvariantCulture, out int count)
                    && count == amount) label = label[(space + 1)..].TrimStart();
            }
            if (label.Length == 0) label = Clean(item.Text(n, "Name", 192));
            if (label.Length == 0 && info != null)
            {
                label = Clean(tile.Text(info, "Name", 96));
                // Original tiledata uses pairs such as "berr%ies/y%" and "coin%s%".
                int open = label.IndexOf('%'), close = label.IndexOf('%', open + 1);
                if (open >= 0 && close > open)
                {
                    string form = label[(open + 1)..close];
                    int slash = form.IndexOf('/');
                    string suffix = amount > 1 ? (slash < 0 ? form : form[..slash])
                        : (slash < 0 ? "" : form[(slash + 1)..]);
                    label = label[..open] + suffix + label[(close + 1)..];
                }
            }
            if (label.Length == 0) return $"Item 0x{graphic:X4}";
            return label.Length <= 64 ? label : label[..(char.IsHighSurrogate(label[63]) ? 63 : 64)];
        }

        static string Clean(string value)
        {
            // Only the first, plain-text line of a cached label crosses the bridge.
            int end = value.AsSpan().IndexOfAny('\n', '\r', '\0');
            if (end >= 0) value = value[..end];
            if (!value.Contains('<')) return value.Trim();
            Span<char> text = stackalloc char[value.Length];
            int length = 0;
            for (int i = 0; i < value.Length; i++)
            {
                if (value[i] == '<')
                {
                    int close = value.IndexOf('>', i + 1);
                    if (close >= 0) { i = close; continue; }
                }
                text[length++] = value[i];
            }
            return new string(text[..length].Trim());
        }
    }
}
