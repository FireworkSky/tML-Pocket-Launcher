using System.Collections;
using System.Reflection;
using System.Runtime.Loader;
using Microsoft.Xna.Framework;
using MobileJoystick;
using Terraria;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.ModLoader.Default;
using Terraria.UI;
using Game = Terraria.Main;

const BindingFlags flags = BindingFlags.Static | BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
string root = File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "source.txt")).Trim();
AssemblyLoadContext.Default.Resolving += (_, id) =>
{
    string path = Directory.EnumerateFiles(Path.Combine(root, "Libraries"), id.Name + ".dll", SearchOption.AllDirectories).FirstOrDefault();
    return path == null ? null : AssemblyLoadContext.Default.LoadFromAssemblyPath(Path.GetFullPath(path));
};
// Initialize the game item APIs without starting graphics, loading saves or installing hooks.
typeof(Game).Assembly.GetType("Terraria.Program").GetField("SavePath", flags).SetValue(null, Path.GetTempPath());
Game.dedServ = true;
Game.myPlayer = 0;
var player = Game.player[0] = new Player();
var modSlots = new ModAccessorySlotPlayer();
ContentInstance.Register(modSlots);
typeof(Player).GetField("modPlayers", flags).SetValue(player, new ModPlayer[] { modSlots });
Game.mouseItem = new Item();
Game.guideItem = new Item();
Recipe.maxRecipes = 0;
Lang.prefix[0] = Terraria.Localization.LocalizedText.Empty;

var bag = new MobileInventorySystem();
var type = bag.GetType();
var session = new MobileControlsSession();
typeof(MobileControlsSession).GetField("current", flags).SetValue(null, session);
var systems = (IDictionary)typeof(MobileControlsSession).GetField("instances", flags).GetValue(session);
systems.Add(type, bag);

// Drive the same press/release path as the inventory renderer, including a drag
// whose start and release both arrived before a draw.
var slotType = type.GetNestedType("InventoryGestureSlot", flags);
var slots = (IList)type.GetField("gestureSlots", flags).GetValue(bag);
object Get(string name) => type.GetField(name, flags).GetValue(bag);
void Set(string name, object value) => type.GetField(name, flags).SetValue(bag, value);
object Call(string name, params object[] args) => type.GetMethod(name, flags).Invoke(bag, args);
object Slot(int index, bool locked = false)
{
    var bounds = new Rectangle(index >= 10 ? 600 : 650, (index % 10) * 50, 48, 48);
    int context = index >= 10 ? ItemSlot.Context.EquipAccessoryVanity : ItemSlot.Context.EquipAccessory;
    var slot = Activator.CreateInstance(slotType, player.armor, context, index, bounds, locked);
    slots.Add(slot);
    return slot;
}
Item Accessory(int id, int wings = 0)
{
    var item = new Item { type = id, netID = id, stack = 1, maxStack = 1, accessory = true, wingSlot = wings };
    item.SetNameOverride("test accessory");
    return item;
}
void Check(bool condition, string name)
{
    if (!condition) throw new InvalidOperationException(name);
    Console.WriteLine("PASS " + name);
}
var layoutType = type.Assembly.GetType("MobileJoystick.MobileInventoryLayout");
Set("layout", Activator.CreateInstance(layoutType, 1280, 576, 18));
Vector2 Center(object slot) => ((Rectangle)slotType.GetProperty("Bounds").GetValue(slot)).Center.ToVector2();
void Gesture(object from, object to)
{
    Set("pointer", Center(from));
    Call("BeginInventoryDrag", from, 0);
    Set("pointerReleased", true);
    Set("pointerReleasePosition", Center(to));
    Call("DrawInventoryGesture", true);
    Set("pointerReleased", false);
}

var a = Slot(3);
var b = Slot(4);
var v = Slot(14);
var empty = Slot(5);
var locked = Slot(8, locked: true);
var wings = player.armor[3] = Accessory(ItemID.AngelWings, 1);
var boots = player.armor[4] = Accessory(ItemID.HermesBoots);
var gps = player.armor[14] = Accessory(ItemID.GPS);
Set("touchInput", true);
Set("pointer", Center(a));
Call("BeginInventoryDrag", a, 0);
Check((bool)Call("CanDropOnSlot", a, b), "occupied accessory accepts wings");
Call("OpenItemDetails", a);
Set("pointer", Center(b));
Call("UpdateDragDistance", Center(b));
Check((bool)Call("IsHighlightedDropSlot", b) && !(bool)Call("IsHighlightedDropSlot", a)
    && Get("itemDetailsItem") == null, "drag hides tooltip and highlights only the destination");
Check(player.armor[3] == wings && player.armor[4] == boots && Game.mouseItem.IsAir, "preview is read-only");
Call("CancelInventoryGesture");
Check(Get("dragSource") == null && player.armor[3] == wings && Game.mouseItem.IsAir, "interrupted drag cancels safely");

// Actual wing equipment also fires a graphics-client achievement. Exercise
// the native three-click transfer with an accessory that needs no client.
var shell = player.armor[3] = Accessory(ItemID.CelestialShell);
Gesture(a, b);
Check(player.armor[3].type == ItemID.HermesBoots && player.armor[4] == shell && Game.mouseItem.IsAir, "native accessory swap");
Check(Get("itemDetailsItem") == shell, "tooltip follows drag");
Gesture(b, a);
Gesture(a, b);
Check(Get("itemDetailsItem") == shell && player.armor[4] == shell && Game.mouseItem.IsAir, "continuous reordering");

Gesture(v, v);
Check(player.armor[14] == gps && Get("itemDetailsItem") == gps, "single tap inspects");
Gesture(v, v);
Check(player.armor[4] == gps && player.armor[14] == shell && Game.mouseItem.IsAir, "paired swap");
Check(Get("itemDetailsItem") == shell, "tooltip stays at tapped slot");

Gesture(v, empty);
Check(player.armor[14].IsAir && player.armor[5].type == ItemID.CelestialShell && Game.mouseItem.IsAir,
    "drag from vanity to empty functional cell");
Check(Get("itemDetailsItem") == player.armor[5] && Get("selectedEquipmentItem") == player.armor[5],
    "selection follows native transfer even if the item instance changes");
Gesture(empty, locked);
Check(player.armor[8].IsAir && player.armor[5].type == ItemID.CelestialShell && Game.mouseItem.IsAir, "locked target rejected");
player.itemAnimation = 1;
Gesture(empty, a);
Check(player.armor[3].type == ItemID.HermesBoots && player.armor[5].type == ItemID.CelestialShell, "no swapping during use");
player.itemAnimation = 0;

player.armor[3] = wings;
var otherWings = player.armor[14] = Accessory(ItemID.DemonWings, 2);
Check(!(bool)Call("CanDropOnSlot", v, b), "reject a second functional wing");
Check(!(bool)Call("CanDropOnSlot", b, v), "check the displaced item on the return leg");
Gesture(b, v);
Check(player.armor[4] == gps && player.armor[14] == otherWings && Game.mouseItem.IsAir, "rejected drop leaves both slots untouched");
Gesture(v, v);
Gesture(v, v);
Check(player.armor[4] == gps && player.armor[14] == otherWings && Game.mouseItem.IsAir, "rejected double tap never picks up the item");
player.armor[14] = Accessory(ItemID.CelestialShell);
Check(!(bool)Call("CanDropOnSlot", v, b), "reject a duplicate outside the drag pair");
player.armor[14] = Accessory(ItemID.WeatherRadio);
Gesture(v, v);
Set("lastItemTapMs", Environment.TickCount64 - 1000);
Gesture(v, v);
Check(player.armor[4] == gps && Game.mouseItem.IsAir, "two slow taps only inspect");
Set("touchInput", false);
Gesture(v, v);
Check(Game.mouseItem.IsAir, "mouse and touch cannot combine into a double tap");
Gesture(v, v);
Check(Game.mouseItem.type == ItemID.WeatherRadio && player.armor[14].IsAir, "mouse double click still picks up");
Game.mouseItem = new Item();
Set("touchInput", true);
player.armor[14] = new Item();
Gesture(b, b);
Gesture(b, b);
Check(player.armor[4].IsAir && player.armor[14] == gps && Get("itemDetailsItem") == gps, "functional double tap into empty vanity");

var bagSlot = Activator.CreateInstance(slotType, player.inventory, ItemSlot.Context.InventoryItem, 0, new Rectangle(50, 50, 48, 48), false);
slots.Add(bagSlot);
player.inventory[0] = Accessory(ItemID.Radar);
Gesture(bagSlot, bagSlot);
Gesture(bagSlot, bagSlot);
Check(player.inventory[0].IsAir && Game.mouseItem.type == ItemID.Radar, "bag double tap still picks up");
Game.mouseItem = new Item();

// Simulate a mod with a restricted accessory pair. Both signed contexts
// must reach the mod's CanAcceptItem even if vanilla would accept the item.
var loader = new AccessorySlotLoader();
var loaders = (IDictionary)typeof(LoaderManager).GetField("loadersByType", flags).GetValue(null);
loaders[typeof(AccessorySlotLoader)] = loader;
var definitions = (IList)typeof(AccessorySlotLoader).BaseType.GetField("list", flags).GetValue(loader);
definitions.Add(new RestrictedSlot());
var slotIds = (IDictionary)typeof(ModAccessorySlotPlayer).GetField("slots", flags).GetValue(modSlots);
slotIds.Add("Test/Restricted", 0);
var extra = new[] { Accessory(ItemID.Radar), Accessory(ItemID.WeatherRadio) };
typeof(ModAccessorySlotPlayer).GetField("exAccessorySlot", flags).SetValue(modSlots, extra);
var modA = Activator.CreateInstance(slotType, extra, ItemSlot.Context.ModdedAccessorySlot, 0, new Rectangle(850, 200, 48, 48), false);
var modV = Activator.CreateInstance(slotType, extra, ItemSlot.Context.ModdedVanityAccessorySlot, 1, new Rectangle(800, 200, 48, 48), false);
slots.Add(modA);
slots.Add(modV);
Gesture(modV, modA);
Check(extra[0].type == ItemID.Radar && extra[1].type == ItemID.WeatherRadio && Game.mouseItem.IsAir, "mod slot rejection");
extra[1] = Accessory(ItemID.LifeformAnalyzer);
Gesture(modV, modA);
Check(extra[0].type == ItemID.LifeformAnalyzer && extra[1].type == ItemID.Radar && Game.mouseItem.IsAir, "mod slot swap");

foreach (var (width, height) in new[] { (854, 384), (1280, 720), (2400, 1080), (1024, 768) })
{
    var layout = Activator.CreateInstance(layoutType, width, height, 18);
    var screen = new Rectangle(0, 0, width, height);
    foreach (int x in new[] { 40, width / 2, width - 100 })
    foreach (int y in new[] { 10, height / 3, height - 60 })
    {
        var anchor = new Rectangle(x, y, 48, 48);
        var panel = (Rectangle)layoutType.GetMethod("EquipmentDetails").Invoke(layout, new object[] { anchor, 900f, 800f });
        if (!screen.Contains(panel) || panel.Intersects(anchor) || panel.Width < 1 || panel.Height < 1)
            throw new InvalidOperationException($"Invalid equipment tooltip {panel} for slot {anchor} on {screen}");
    }
}
Console.WriteLine("PASS 36 tooltip anchors across four screen sizes");

sealed class RestrictedSlot : ModAccessorySlot
{
    public override bool CanAcceptItem(Item item, AccessorySlotType context) =>
        context != AccessorySlotType.FunctionalSlot || item.type != ItemID.WeatherRadio;
}
