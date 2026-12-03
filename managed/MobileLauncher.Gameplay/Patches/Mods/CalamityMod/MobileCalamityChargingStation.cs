using System;
using System.Reflection;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.Audio;
using Terraria.DataStructures;
using Terraria.GameContent;
using Terraria.GameInput;
using Terraria.ID;
using Terraria.ModLoader;

namespace MobileJoystick;

public sealed partial class MobileCalamityUiSystem
{
	private sealed record BatteryMachine(string ViewedId, PropertyInfo Cells, PropertyInfo Center, int IconType, bool Output);
	private static BatteryMachine charger, factory;
	private static FieldInfo pluggedItem;
	private static MethodInfo syncPluggedItem;
	private static int powerCellType;
	private static Item powerCellIcon;

	private void RegisterCharger(Mod calamity)
	{
		if (!calamity.TryFind<ModItem>("DraedonPowerCell", out var cell)) return;
		powerCellType = cell.Type;
		powerCellIcon = new Item(powerCellType);
		RegisterCodebreaker(calamity);
		charger = RegisterBatteryMachine(calamity, "ChargingStation", "CurrentlyViewedChargerID", false);
		factory = RegisterBatteryMachine(calamity, "PowerCellFactory", "CurrentlyViewedFactoryID", true);
	}

	private BatteryMachine RegisterBatteryMachine(Mod mod, string name, string viewedId, bool output)
	{
		Type entity = mod.Code.GetType("CalamityMod.TileEntities.TE" + name);
		var cells = entity?.GetProperty("CellStack", Flags);
		var center = entity?.GetProperty("Center", Flags);
		var draw = mod.Code.GetType("CalamityMod.UI.DraedonsArsenal." + name + "UI")?.GetMethod("Draw", Flags, null, new[] { typeof(SpriteBatch) }, null);
		if (cells?.PropertyType != typeof(short) || !cells.CanRead || !cells.CanWrite || center?.PropertyType != typeof(Vector2)
			|| draw?.IsStatic != true || draw.ReturnType != typeof(void) || !mod.TryFind<ModItem>(name + "Item", out var icon)) return null;
		if (!output) {
			pluggedItem = entity.GetField("PluggedItem", Flags);
			syncPluggedItem = entity.GetMethod("SendItemSyncPacket", Flags, null, Type.EmptyTypes, null);
			if (pluggedItem?.FieldType != typeof(Item) || syncPluggedItem == null) return null;
		}
		var machine = new BatteryMachine(viewedId, cells, center, icon.Type, output);
		// The mod updates cells in its Draw call. Give a visible mobile panel exclusive
		// ownership of that machine; let the native draw still clear invalid/expired IDs.
		hooks.Add(new Hook(draw, (Action<Action<SpriteBatch>, SpriteBatch>)((orig, batch) => {
			if (!TryGetMachine(machine, out _)) orig(batch);
		})));
		return machine;
	}

	private static bool TryGetMachine(BatteryMachine machine, out TileEntity entity)
	{
		entity = null;
		if (machine == null || !MobileInventorySystem.Active || !Main.hasFocus) return false;
		Player p = Main.LocalPlayer;
		return !p.dead && !p.channel && p.chest == -1 && Member(CalamityPlayer, machine.ViewedId) is int id && id >= 0
			&& TileEntity.ByID.TryGetValue(id, out entity) && machine.Cells.DeclaringType.IsInstanceOfType(entity)
			&& Vector2.DistanceSquared(p.Center, (Vector2)machine.Center.GetValue(entity)) <= 160f * 160f;
	}

	private static Rectangle BatterySlot(BatteryMachine machine, bool weapon)
	{
		int w = PlayerInput.RealScreenWidth, h = PlayerInput.RealScreenHeight;
		int side = Math.Max(1, (int)(Math.Min(w / 1280f, h / 576f) * 52f));
		int gap = Math.Max(2, side / 8);
		int left = w / 2 - side / 2;
		// Separate the factory output from the charger's cells even if both mod IDs are live.
		if (machine.Output && TryGetMachine(charger, out _)) left += side + gap;
		return new Rectangle(left, (int)(h * .54f) + (weapon ? -side - gap : 0), side, side);
	}

	private static bool HitMachine(BatteryMachine machine, Vector2 pointer, out TileEntity entity, out bool weapon)
	{
		weapon = false;
		if (!TryGetMachine(machine, out entity)) return false;
		Point point = pointer.ToPoint();
		weapon = !machine.Output && BatterySlot(machine, true).Contains(point);
		return weapon || BatterySlot(machine, false).Contains(point);
	}

	internal static bool IsMachineSlot(Vector2 pointer, bool includeEmptyCursorCellSlot = true) =>
		HitMachine(charger, pointer, out _, out _) || HitMachine(factory, pointer, out _, out _)
		|| TryGetCodebreakerSlot(pointer, out _, out var schematic) && (!schematic.IsEmpty || includeEmptyCursorCellSlot || !Main.mouseItem.IsAir);

	internal static void DrawBatteryPanels(SpriteBatch batch)
	{
		Draw(charger);
		Draw(factory);
		void Draw(BatteryMachine machine) {
			if (!TryGetMachine(machine, out var entity)) return;
			Rectangle cell = BatterySlot(machine, false);
			Rectangle top = cell;
			if (!machine.Output) {
				top = BatterySlot(machine, true);
				DrawSlot(top, (Item)pluggedItem.GetValue(entity), -1);
			}
			DrawSlot(cell, powerCellIcon, (short)machine.Cells.GetValue(entity));
			Utils.DrawBorderString(batch, Lang.GetItemNameValue(machine.IconType), new Vector2(top.Center.X, top.Top - 2), Color.White, Math.Clamp(cell.Width / 76f, .6f, 1.25f), .5f, 1f);
		}
		void DrawSlot(Rectangle r, Item icon, int count) {
			batch.Draw(TextureAssets.InventoryBack.Value, r, Color.White);
			if (icon != null && !icon.IsAir) MobileJoystickSystem.DrawItemIcon(batch, icon, r.Center.ToVector2(), r.Width * .62f, count == 0 ? Color.White * .4f : Color.White);
			if (count >= 0) Utils.DrawBorderString(batch, count.ToString(), new Vector2(r.Right - 4, r.Bottom - 2), Color.White, Math.Clamp(r.Width / 90f, .55f, 1f), 1f, 1f);
		}
	}

	internal static bool TryUseMachineSlot(Vector2 pointer, Item source, int amount, bool sourceAllowed)
	{
		BatteryMachine machine = charger;
		if (!HitMachine(machine, pointer, out var entity, out bool weapon)) {
			machine = factory;
			if (!HitMachine(machine, pointer, out entity, out weapon)) {
				if (!TryGetCodebreakerSlot(pointer, out var computer, out var schematic)) return false;
				if (!schematic.IsEmpty) return UseCodebreakerSchematic(computer, schematic, pointer, source, sourceAllowed);
				return source != null && !source.IsAir && DropCodebreakerCells(computer, source, amount, sourceAllowed);
			}
		}
		if (!sourceAllowed || source == null || (!Main.mouseItem.IsAir && !ReferenceEquals(source, Main.mouseItem))) return true;
		bool cursor = ReferenceEquals(source, Main.mouseItem);
		if (weapon) {
			if (!cursor) return true;
			Item docked = (Item)pluggedItem.GetValue(entity);
			if (source.IsAir ? docked == null || docked.IsAir : !UsesCharge(source)) return true;
			pluggedItem.SetValue(entity, source);
			Main.mouseItem = docked ?? new Item();
			syncPluggedItem.Invoke(entity, null);
		} else {
			int stored = (short)machine.Cells.GetValue(entity);
			if (stored < 0) return true;
			if (source.IsAir || machine.Output) {
				if (!cursor || stored == 0 || !source.IsAir && source.type != powerCellType) return true;
				int space = source.IsAir ? powerCellIcon.maxStack : source.maxStack - source.stack;
				int taken = Math.Min(space, stored);
				if (taken <= 0) return true;
				int total = taken + (source.IsAir ? 0 : source.stack);
				if (source.IsAir) source.SetDefaults(powerCellType);
				source.stack = total;
				machine.Cells.SetValue(entity, (short)(stored - taken));
			} else {
				if (source.type != powerCellType) return true;
				int moved = Math.Min(Math.Min(source.maxStack, short.MaxValue) - stored, amount > 0 ? Math.Min(amount, source.stack) : source.stack);
				if (moved <= 0) return true;
				machine.Cells.SetValue(entity, (short)(stored + moved));
				source.stack -= moved;
				if (source.stack == 0) source.TurnToAir();
			}
		}
		SoundEngine.PlaySound(SoundID.Grab);
		Recipe.FindRecipes();
		return true;
	}

	private static bool UsesCharge(Item item)
	{
		foreach (var global in item.Globals)
			if (global.GetType().FullName == "CalamityMod.Items.CalamityGlobalItem") return Member(global, "UsesCharge") is true;
		return false;
	}
}
