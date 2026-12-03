using System;
using System.Collections.Generic;
using System.Reflection;
using Microsoft.Xna.Framework;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.Audio;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	private const int TrashPageSize = 6;
	private readonly List<Hook> trashHooks = new();
	private PropertyInfo trashConfig, trashInstance, recentTrash, blockedTrash;
	private FieldInfo trashEnabled;
	private MethodInfo addBlocked, addRecent, removeTrash;
	private bool trashOpen, trashDropConsumed;
	private int trashPage;
	private readonly Item emptyTrash = new();

	public override void PostSetupContent()
	{
		LoadUpperSkill();
		LoadFargoLayout();
		LoadStatsLayout();
		if (!ModLoader.TryGetMod("ImproveGame", out var mod)) return;
		const string ns = "ImproveGame.UI.AutoTrash.";
		var type = mod.Code.GetType(ns + "AutoTrashPlayer");
		var config = mod.Code.GetType("ImproveGame.Common.Configs.UIConfigs");
		trashConfig = config?.GetProperty("Instance");
		trashEnabled = config?.GetField("QoLAutoTrash");
		trashInstance = type?.GetProperty("Instance");
		recentTrash = type?.GetProperty("RecentlyThrownAwayItems");
		blockedTrash = type?.GetProperty("ThrowAwayItems");
		addBlocked = type?.GetMethod("EnterThrowAwayItems", [typeof(Item)]);
		addRecent = type?.GetMethod("EnterRecentlyThrownAwayItems", [typeof(Item)]);
		removeTrash = type?.GetMethod("RemoveItem", [typeof(Item)]);
		var strip = mod.Code.GetType(ns + "InventoryTrashGUI")?.GetProperty("Enabled")?.GetMethod;
		var list = mod.Code.GetType(ns + "GarbageListGUI")?.GetProperty("Enabled")?.GetMethod;
		if (strip == null || list == null || trashEnabled?.FieldType != typeof(bool) || trashConfig == null
			|| trashInstance == null || recentTrash?.PropertyType != typeof(List<Item>) || blockedTrash?.PropertyType != typeof(List<Item>)
			|| addBlocked == null || addRecent == null || removeTrash == null) return;
		try {
			// RuntimeDetour's original-call delegate must match the concrete
			// receiver, which comes from the optional mod's assembly.
			var filter = typeof(MobileInventorySystem).GetMethod(nameof(FilterTrashWidget), BindingFlags.NonPublic | BindingFlags.Instance);
			foreach (var getter in new[] { strip, list }) {
				Type root = getter.DeclaringType;
				Type original = typeof(Func<,>).MakeGenericType(root, typeof(bool));
				Type handler = typeof(Func<,,>).MakeGenericType(original, root, typeof(bool));
				trashHooks.Add(new Hook(getter, filter.MakeGenericMethod(root).CreateDelegate(handler, this)));
			}
		} catch (Exception error) {
			UnloadTrashHooks();
			MobileControlsSession.Logger.Warn("ImproveGame AutoTrash adapter unavailable", error);
		}
	}

	private bool FilterTrashWidget<TWidget>(Func<TWidget, bool> original, TWidget root)
		=> original(root) && !(Active && TrashPlayer != null);

	private void UnloadTrashHooks()
	{
		foreach (var hook in trashHooks) hook.Dispose();
		trashHooks.Clear();
	}

	private ModPlayer TrashPlayer => trashHooks.Count == 2 && trashConfig.GetValue(null) is object config
		&& trashEnabled.GetValue(config) is true && trashInstance.GetValue(null) is ModPlayer player
		&& player.Player == Main.LocalPlayer ? player : null;

	private Rectangle TrashPart(int x, int y, int width = 44, int height = 44)
	{
		Rectangle ammo = layout.CoinAmmo(54), safe = layout.SafeViewport;
		float unit = ammo.Width / 44f;
		int Px(int value) => (int)MathF.Round(value * unit);
		int left = ammo.Right + Px(11);
		if (left + Px(94) > safe.Right) left = layout.CoinAmmo(50).Bounds.Left - Px(105);
		left = Math.Clamp(left, safe.Left, Math.Max(safe.Left, safe.Right - Px(94)));
		int top = Math.Clamp(ammo.Top, safe.Top, Math.Max(safe.Top, safe.Bottom - Px(274)));
		return new Rectangle(left + Px(x), top + Px(y), Math.Max(1, Px(width)), Math.Max(1, Px(height)));
	}
	private Rectangle TrashPanelBounds => TrashPart(0, 52, 94, 222);
	private Rectangle TrashCell(int i) => TrashPart(i % 2 * 50, 80 + i / 2 * 50);
	private bool TrashPanelVisible => trashOpen && leftPage == 0 && TrashPlayer != null;

	private void DrawTrashButton()
	{
		if (TrashPlayer == null) { trashOpen = false; return; }
		var button = TrashPart(0, 0);
		RecordHitArea(button);
		InventoryButtonSurface(button, trashOpen ? "ToolSelected" : "Tool", Color.White * .86f);
		Text(T("AutoTrashButton"), button, .75f);
		Tooltip(button, T("AutoTrash"));
		if (!Click(button)) return;
		bool open = !trashOpen;
		CancelInventoryGesture();
		trashOpen = open;
		trashPage = 0;
	}

	private void DrawTrashPanel(bool fresh)
	{
		if (!TrashPanelVisible || inventoryToolsOpen) return;
		RecordHitArea(TrashPanelBounds);
		var player = TrashPlayer;
		var recent = (List<Item>)recentTrash.GetValue(player);
		var blocked = (List<Item>)blockedTrash.GetValue(player);
		int last = Math.Max(1, (blocked.Count + TrashPageSize - 1) / TrashPageSize);
		trashPage = Math.Clamp(trashPage, 0, last);
		// Earlier controls were masked under this row. Only give this panel the
		// press if it actually starts here, never the press that opened it.
		if (fresh && TrashPanelBounds.Contains(pointer.ToPoint()) && !trashDropConsumed) used = false;
		if (trashDropConsumed) used = true;
		var items = trashPage == 0 ? recent : blocked;
		int start = Math.Max(0, trashPage - 1) * TrashPageSize;
		Text(trashPage == 0 ? T("AutoTrashRecent") : $"{T("AutoTrashRules")} {trashPage}/{last}", TrashPart(0, 52, 94, 24), .72f);
		for (int i = 0; i < TrashPageSize; i++) {
			var bounds = TrashCell(i);
			var item = start + i < items.Count ? items[start + i] : emptyTrash;
			DrawPhoneSlot(item, ItemSlot.Context.TrashItem, i, bounds);
			if (!item.IsAir) Tooltip(bounds, item.Name);
			if (!Click(bounds) || Main.LocalPlayer.ItemAnimationActive) continue;
			if (!Main.mouseItem.IsAir) {
				if (trashPage == 0 && !Main.mouseItem.favorited) StoreTrash(player, Main.mouseItem);
			} else if (!item.IsAir) {
				// Rules can outlive the six recoverable stacks. Only a real recent
				// entry can be returned, including its stack, prefix and mod data.
				Item recovered = recent.Find(entry => entry.type == item.type)?.Clone();
				removeTrash.Invoke(player, [item]);
				if (recovered != null) Main.mouseItem = recovered;
				Recipe.FindRecipes();
			}
		}
		if (TextButton(TrashPart(0, 232, 44, 42), "<")) trashPage = trashPage == 0 ? last : trashPage - 1;
		if (TextButton(TrashPart(50, 232, 44, 42), ">")) trashPage = trashPage == last ? 0 : trashPage + 1;
	}

	private void StoreTrash(ModPlayer player, Item item)
	{
		addBlocked.Invoke(player, [item]);
		addRecent.Invoke(player, [item]);
		item.TurnToAir();
		SoundEngine.PlaySound(SoundID.Grab);
		Recipe.FindRecipes();
	}

	private bool TryTrashDrop(Point point, InventoryGestureSlot source)
	{
		if (!TrashPanelVisible || inventoryToolsOpen || !TrashPanelBounds.Contains(point)) return false;
		trashDropConsumed = true;
		if (trashPage != 0 || source.Locked || !ReferenceEquals(source.Items, Main.LocalPlayer.inventory) || source.Index >= 58
			|| source.Item.IsAir || source.Item.favorited || !Main.mouseItem.IsAir || Main.LocalPlayer.ItemAnimationActive) return true;
		for (int i = 0; i < TrashPageSize; i++) {
			if (!TrashCell(i).Contains(point)) continue;
			var item = dragAmount > 0 ? ItemLoader.TransferWithLimit(source.Item, dragAmount) : source.Item;
			StoreTrash(TrashPlayer, item);
			splitSource = null;
			break;
		}
		return true;
	}

	private void DrawTrashDropPreview()
	{
		if (!TrashPanelVisible || inventoryToolsOpen || trashPage != 0 || dragSource.Value.Item.favorited) return;
		for (int i = 0; i < TrashPageSize; i++) {
			var bounds = TrashCell(i);
			if (bounds.Contains(pointer.ToPoint())) Border(bounds, Color.OrangeRed);
		}
	}
}
