using System;
using System.Reflection;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public sealed partial class MobileExternalUiSystem
{
	private const string MagicStorageStateName = "MagicStorage.UI.States.StorageUIState";
	private const string MagicStoragePageName = "MagicStorage.UI.States.StorageUIState+StoragePage";
	private const string MagicCraftingStateName = "MagicStorage.UI.States.CraftingUIState";
	private const string MagicCraftingPageName = "MagicStorage.UI.States.CraftingUIState+RecipesPage";
	private const string MagicStorageSlotName = "MagicStorage.UI.MagicStorageItemSlot";
	private const string MagicStorageZoneName = "MagicStorage.UI.NewUISlotZone";

	private static Type cachedCraftingStateType, cachedCraftingPageType;
	private static FieldInfo craftingStorageZoneField, craftingResultZoneField, craftingStationZoneField;

	internal static Rectangle MagicStorageDropBounds(Vector2 point)
	{
		if (!TryGetMagicStorageDropTarget(point, out _, out UIElement highlight, out float scale))
			return Rectangle.Empty;
		var bounds = highlight.GetDimensions();
		return ScreenBounds(bounds.X, bounds.Y, bounds.Width, bounds.Height, scale);
	}

	internal static bool TryGetMagicStorageDropTarget(Vector2 screenPoint, out UIElement targetSlot, out UIElement highlightElement, out float scale)
	{
		targetSlot = null;
		highlightElement = null;
		scale = 1f;
		if (Main.gameMenu || Main.mapFullscreen || MobileJoystickConfig.Instance?.EnableMobileControls != true) return false;

		for (int pass = 0; pass < 2; pass++) {
			var panels = pass == 0 ? drawingInterfaces : visibleInterfaces;
			for (int i = panels.Count - 1; i >= 0; i--) {
				var panel = panels[i];
				if (!ReferenceEquals(panel.Interface.CurrentState, panel.State)) continue;
				string stateName = panel.State.GetType().FullName;
				bool isStorage = stateName == MagicStorageStateName;
				bool isCrafting = !isStorage && stateName == MagicCraftingStateName;
				if (!isStorage && !isCrafting) continue;

				UIElement hit = panel.State.GetElementAt(screenPoint / panel.Scale);
				if (hit == null || hit == panel.State) continue;

				UIElement slot = null;
				UIElement zone = null;
				UIElement storagePage = null;
				UIElement recipesPage = null;
				for (UIElement current = hit; current != null && current != panel.State; current = current.Parent) {
					string name = current.GetType().FullName;
					if (slot == null && name == MagicStorageSlotName) slot = current;
					else if (zone == null && name == MagicStorageZoneName) zone = current;
					else if (isStorage && storagePage == null && name == MagicStoragePageName) storagePage = current;
					else if (isCrafting && recipesPage == null && name == MagicCraftingPageName) recipesPage = current;
				}

				if (zone == null && slot == null) continue;
				if (isStorage && storagePage == null) continue;
				if (isCrafting && !IsDepositableCraftingZone(panel.State, recipesPage, zone)) continue;

				targetSlot = slot ?? FirstMagicStorageSlot(zone);
				if (targetSlot == null) continue;
				highlightElement = zone ?? targetSlot;
				scale = panel.Scale;
				return true;
			}
		}
		return false;
	}

	private static bool IsDepositableCraftingZone(UIState state, UIElement recipesPage, UIElement zone)
	{
		if (zone == null) return false;
		Type stateType = state.GetType();
		if (cachedCraftingStateType != stateType) {
			cachedCraftingStateType = stateType;
			craftingStorageZoneField = stateType.GetField("storageZone", Flags);
			craftingResultZoneField = stateType.GetField("resultZone", Flags);
		}
		if (ReferenceEquals(zone, craftingStorageZoneField?.GetValue(state))
			|| ReferenceEquals(zone, craftingResultZoneField?.GetValue(state)))
			return true;

		if (recipesPage != null) {
			Type pageType = recipesPage.GetType();
			if (cachedCraftingPageType != pageType) {
				cachedCraftingPageType = pageType;
				craftingStationZoneField = pageType.GetField("stationZone", Flags);
			}
			if (ReferenceEquals(zone, craftingStationZoneField?.GetValue(recipesPage)))
				return true;
		}
		return false;
	}

	private static UIElement FirstMagicStorageSlot(UIElement parent)
	{
		if (parent == null) return null;
		foreach (UIElement child in parent.Children) {
			if (child.GetType().FullName == MagicStorageSlotName) return child;
			UIElement nested = FirstMagicStorageSlot(child);
			if (nested != null) return nested;
		}
		return null;
	}

	private static void UnloadMagicStorage()
	{
		cachedCraftingStateType = null;
		cachedCraftingPageType = null;
		craftingStorageZoneField = null;
		craftingResultZoneField = null;
		craftingStationZoneField = null;
	}
}

public partial class MobileInventorySystem
{
	// StorageAccess and portable access anchor a tile entity, but Magic Storage
	// draws its own panel in a layer above the inventory.
	private static bool RequiresNativeTileInventory()
	{
		var anchor = Main.LocalPlayer.tileEntityAnchor;
		if (!anchor.InUse) return false;
		var entity = anchor.GetTileEntity();
		if (entity is ModTileEntity modded && modded.Mod.Name == "MagicStorage") return false;
		return DisplayInventory.Read(entity).Owner == null
			|| !WorldGen.InWorld(entity.Position.X, entity.Position.Y)
			|| !entity.IsTileValidForEntity(entity.Position.X, entity.Position.Y);
	}

	private bool TryTransferToMagicStorage(Vector2 dropPosition)
	{
		var source = dragSource.Value;
		if (source.Locked || source.Item.IsAir || !Main.mouseItem.IsAir
			|| Main.LocalPlayer.itemAnimation != 0 || Main.LocalPlayer.itemTime != 0)
			return false;
		if (!MobileExternalUiSystem.TryGetMagicStorageDropTarget(dropPosition, out UIElement slot, out _, out float scale))
			return false;

		int previousOverride = Main.cursorOverride;
		try {
			Main.cursorOverride = 0;
			if (dragAmount > 0 && dragAmount < source.Item.stack)
				Main.mouseItem = ItemLoader.TransferWithLimit(source.Item, dragAmount);
			else
				NativeTouchClick(() => ItemSlot.LeftClick(source.Items, source.Context, source.Index));

			if (Main.mouseItem.IsAir) return true;
			try {
				// Magic Storage handles stacking, capacity checks, sound, refresh and multiplayer sync.
				slot.LeftClick(new UIMouseEvent(slot, dropPosition / scale));
			} finally {
				if (!Main.mouseItem.IsAir) {
					if (source.Item.IsAir || (source.Item.type == Main.mouseItem.type && source.Item.prefix == Main.mouseItem.prefix))
						NativeTouchClick(() => ItemSlot.LeftClick(source.Items, source.Context, source.Index));
					if (!Main.mouseItem.IsAir)
						Main.mouseItem = Main.LocalPlayer.GetItem(Main.myPlayer, Main.mouseItem, GetItemSettings.InventoryUIToInventorySettingsShowAsNew);
				}
			}
			splitSource = null;
			Recipe.FindRecipes();
			Main.LocalPlayer.mouseInterface = true;
			return true;
		} finally {
			Main.cursorOverride = previousOverride;
		}
	}
}
