using System.Collections;
using System.Reflection;

namespace Memento;

internal sealed partial class CompanionReader
{
    internal bool ItemActionsAvailable => itemActions != null;

    bool SamePlayer(object p) => inventoryOwner != null && inventoryOwner.TryGetTarget(out var owner) &&
        ReferenceEquals(owner, p);

    // Called at the end of an actual game Update. Never dispatch a saved object
    // reference or replay an operation later, even if the game is busy right now.
    internal string ExecuteItem(ItemRequest request)
    {
        if (itemActions == null) return "unavailable";
        if (request == null || request.itemId is < 0x40000000 or >= 0x80000000 ||
            request.amount is < 1 or > ushort.MaxValue) return "invalid";
        if (inventory == null || playerId == 0 || request.playerId != playerId ||
            (request.revision & ~255L) != inventory.revision) return "changed";
        try
        {
            var current = world.Get(null, "Instance");
            var p = current != null && (bool)world.Get(current, "InGame") ? world.Get(current, "Player") : null;
            if (p == null || !SamePlayer(p) || playerId != (uint)player.Get(p, "Serial")) return "changed";

            // Membership, stack quantities and slot contents can change between
            // the one-second inventory samples. Refresh synchronously on this tap.
            var observed = new Dictionary<uint, object>();
            var live = inventorySource.Read(current, p, playerId, inventory, observed);
            if (!ReferenceEquals(live, inventory))
            {
                inventory = live;
                return "changed";
            }
            nextDetails = 0;
            return itemActions.Execute(request, current, p, inventorySource, live, observed);
        }
        catch { return "failed"; } // A binding or game exception must never escape into the update loop.
    }

    // Resolve the supported client's own action entry points once on the worker.
    // MoveRequest is the same operation used by TazUO's object action queue. Run
    // its normal Execute method only when that queue and the cursor are idle.
    sealed class ItemActions
    {
        readonly Members client, controller, uo, cursor, hold, ui, cooldown, queue, connection, profile;
        readonly Members world, player, target, item;
        readonly MethodInfo doubleClick, equip, execute, beginCooldown;
        readonly ConstructorInfo move;
        readonly Type layer;
        readonly object noLayer, moveType;

        internal ItemActions(Assembly assembly)
        {
            Type T(string suffix) => assembly.GetType("ClassicUO." + suffix, true)!;
            const BindingFlags flags = BindingFlags.Public | BindingFlags.NonPublic;
            MethodInfo Static(string type, string name, params Type[] types) =>
                T(type).GetMethod(name, flags | BindingFlags.Static, null, types, null)
                    ?? throw new MissingMethodException(type, name);

            client = new(T("Client"), "Game");
            controller = new(T("GameController"), "UO");
            uo = new(T("UltimaOnline"), "GameCursor");
            cursor = new(T("Game.GameCursor"), "ItemHold");
            hold = new(T("Game.ItemHold"), "Enabled");
            ui = new(T("Game.Managers.UIManager"), "IsDragging", "IsModalOpen");
            cooldown = new(T("Game.Managers.GlobalActionCooldown"), "IsOnCooldown");
            queue = new(T("Game.Managers.ObjectActionQueue"), "Instance", "GetCurrentQueuedCount");
            connection = new(T("Network.AsyncNetClient"), "Socket", "IsConnected");
            profile = new(T("Configuration.ProfileManager"), "CurrentProfile");
            world = new(T("Game.World"), "Items", "TargetManager");
            player = new(T("Game.GameObjects.Mobile"), "IsDead", "IsDestroyed");
            target = new(T("Game.Managers.TargetManager"), "IsTargeting");
            item = new(T("Game.GameObjects.Item"), "Container", "Layer", "IsMulti");
            layer = T("Game.Data.Layer");
            noLayer = Enum.Parse(layer, "Invalid");
            var kind = T("Game.Managers.Structs.MoveType");
            moveType = Enum.Parse(kind, "Move");
            var request = T("Game.Managers.Structs.MoveRequest");
            move = request.GetConstructor(flags | BindingFlags.Instance, null,
                [typeof(uint), typeof(uint), typeof(ushort), typeof(int), typeof(int), typeof(int), layer, kind],
                null) ?? throw new MissingMethodException(request.FullName, ".ctor");
            execute = request.GetMethod("Execute", flags | BindingFlags.Instance, null, Type.EmptyTypes, null)
                ?? throw new MissingMethodException(request.FullName, "Execute");
            equip = Static("Game.Managers.Structs.MoveRequest", "EquipItem", typeof(uint), layer);
            doubleClick = Static("Game.GameActions", "DoubleClick", T("Game.World"), typeof(uint), typeof(bool), typeof(bool));
            beginCooldown = Static("Game.Managers.GlobalActionCooldown", "BeginCooldown");
        }

        string InputBlock(object current, object p)
        {
            if ((bool)player.Get(p, "IsDead") || (bool)player.Get(p, "IsDestroyed")) return "blocked";
            var manager = world.Get(current, "TargetManager");
            var socket = connection.Get(null, "Socket");
            if (manager == null || socket == null || !(bool)connection.Get(socket, "IsConnected") ||
                profile.Get(null, "CurrentProfile") == null) return "unavailable";
            var game = client.Get(null, "Game");
            var instance = game == null ? null : controller.Get(game, "UO");
            var pointer = instance == null ? null : uo.Get(instance, "GameCursor");
            var held = pointer == null ? null : cursor.Get(pointer, "ItemHold");
            if (held == null) return "unavailable";
            var actions = queue.Get(null, "Instance");
            if ((bool)hold.Get(held, "Enabled") || (bool)target.Get(manager, "IsTargeting") ||
                (bool)ui.Get(null, "IsDragging") || (bool)ui.Get(null, "IsModalOpen") ||
                (bool)cooldown.Get(null, "IsOnCooldown") ||
                (actions != null && queue.Number(actions, "GetCurrentQueuedCount") != 0)) return "busy";
            return null;
        }

        internal string Execute(ItemRequest tap, object current, object p, InventorySource source,
            Inventory live, Dictionary<uint, object> observed)
        {
            bool root = tap.itemId == live.packId;
            Row row = Array.Find(live.items, r => r.id == tap.itemId);
            if (!root && row.id == 0) return "invalid";
            if (row.layer == "Mount") return "blocked";
            if (world.Get(current, "Items") is not IDictionary index) return "unavailable";
            // The inventory walk followed the player's linked lists. Cross-check
            // each selected path with the game's serial index and reject any
            // destination inside the item being moved.
            bool Owned(uint id, uint forbidden = 0)
            {
                for (int i = 0; i < observed.Count; i++)
                {
                    if (id is < 0x40000000 or >= 0x80000000 || id == forbidden ||
                        !observed.TryGetValue(id, out var entry) || !ReferenceEquals(entry, index[id]) ||
                        (bool)item.Get(entry, "IsMulti")) return false;
                    id = (uint)item.Get(entry, "Container");
                    if (id == tap.playerId) return true;
                }
                return false;
            }

            if (!Owned(tap.itemId)) return "changed";
            int slot = 0;
            bool equipped = !string.IsNullOrEmpty(row.layer);
            switch (tap.action)
            {
                case "use":
                    if (tap.destination != 0 || tap.amount != 1) return "invalid";
                    break;
                case "equip":
                    if (root || equipped || tap.destination != 0 || tap.amount != 1 ||
                        (slot = source.EquipSlot(row)) == 0) return "invalid";
                    foreach (Row worn in live.items)
                        if (worn.layer.Length != 0 && item.Number(observed[worn.id], "Layer") == slot)
                            return "blocked";
                    break;
                case "unequip":
                    if (!equipped || tap.amount != 1 || live.packId == 0 || tap.destination != live.packId)
                        return "invalid";
                    if (!Owned(live.packId)) return "changed";
                    break;
                case "move":
                    if (root || equipped || tap.amount > row.amount || tap.destination == 0 ||
                        tap.destination == row.parent || tap.destination == tap.itemId ||
                        (tap.destination != live.packId && !live.items.Any(r => r.id == tap.destination && r.bag)) ||
                        !Owned(tap.destination, tap.itemId)) return "invalid";
                    if (tap.amount < row.amount && !source.CanSplit(row)) return "blocked";
                    break;
                default: return "invalid";
            }

            string blocked = InputBlock(current, p);
            if (blocked != null) return blocked;
            if (tap.action == "use")
            {
                // Same arguments as TazUO's ObjectActionQueueItem.DoubleClick
                // callback. The interaction was validated now, so do not queue it.
                doubleClick.Invoke(null, [current, tap.itemId, false, true]);
            }
            else
            {
                object request = tap.action == "equip" ?
                    equip.Invoke(null, [tap.itemId, Enum.ToObject(layer, slot)]) :
                    move.Invoke([tap.itemId, tap.destination, (ushort)tap.amount, 65535, 65535, 0, noLayer, moveType]);
                if (request == null) return "changed";
                execute.Invoke(request, null);
            }
            beginCooldown.Invoke(null, null);
            return "sent"; // Server acceptance comes only from subsequent world updates.
        }
    }
}
