using System;
using System.IO;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.Audio;
using Terraria.GameContent;
using Terraria.ID;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	private bool inventoryToolsOpen, toolsBlockFrame, toolsOpenAtFrameStart;
	private string heldHint;
	private Rectangle heldHintBounds;
	private ulong heldHintExpires;
	private string QuickStackGlyph => MobileJoystickConfig.Instance.QuickStackToNearbyChests ? "QuickStackNearby" : "QuickStackCurrent";

	private void QuickStackInventory()
	{
		if (MobileJoystickConfig.Instance.QuickStackToNearbyChests) Main.LocalPlayer.QuickStackAllChests();
		else if (Main.LocalPlayer.chest != -1) ChestUI.QuickStack(Terraria.DataStructures.ContainerTransferContext.FromUnknown(Main.LocalPlayer));
		Recipe.FindRecipes();
	}

	private void BeginInventoryToolsFrame()
	{
		toolsOpenAtFrameStart = inventoryToolsOpen;
		toolsBlockFrame = inventoryToolsOpen;
		if (!inventoryToolsOpen) return;
		used = true;
		bool inside = layout.InventoryTools.Contains(pointer.ToPoint());
		for (int i = 0; !inside && i < 3; i++) inside = layout.InventoryTool(i).Contains(pointer.ToPoint());
		if (pointerPressed && (!inside || layout.LeftAction(8).Contains(pointer.ToPoint())))
			inventoryToolsOpen = false;
	}

	private void DrawInventoryTools(bool fresh)
	{
		toolsBlockFrame = false;
		if (!inventoryToolsOpen) return;
		// Opening and outside-dismissal presses cannot also act on the covered slots.
		used = !fresh || !toolsOpenAtFrameStart;
		InventoryFrame(layout.InventoryTools, "Tool", Color.White);
		DrawInventoryBuilderToggle(BuilderToggle.RulerLine, layout.InventoryTool(0), "Ruler", T("Ruler"));
		DrawInventoryBuilderToggle(BuilderToggle.BlockSwap, layout.InventoryTool(1), BuilderToggle.BlockSwap.CurrentState == 0 ? "BlockSwapOn" : "BlockSwapOff", T("BlockSwap"));
		string hint = MobileJoystickConfig.Instance.QuickStackToNearbyChests
			? T("DisableQuickStackToNearbyChests")
			: T("EnableQuickStackToNearbyChests");
		if (!IconButton(layout.InventoryTool(2), QuickStackGlyph, hint)) return;
		var config = MobileJoystickConfig.Instance;
		bool previous = config.QuickStackToNearbyChests;
		config.QuickStackToNearbyChests = !previous;
		try { config.SaveFromMobileMenu(); }
		catch (Exception error) when (error is IOException or UnauthorizedAccessException) {
			config.QuickStackToNearbyChests = previous;
			MobileControlsSession.Logger.Warn("Unable to save inventory quick-stack preference", error);
			Main.NewText(T("UnableToSaveSettings"), Color.OrangeRed);
		}
	}

	private void DrawInventoryBuilderToggle(BuilderToggle toggle, InventoryElement bounds, string glyph, string name)
	{
		bool enabled = toggle.Active();
		InventoryButtonSurface(bounds, "Tool", Color.White * .86f, enabled);
		if (!DrawElement(bounds, enabled ? Color.White : Color.White * .3f, glyph)) InventoryGlyph(glyph, bounds, Color.White * (!enabled ? .3f : toggle.CurrentState == 0 ? 1f : .55f));
		string label = name + T("LabelSeparator") + (toggle.CurrentState == 0 ? T("Enabled") : T("Disabled"));
		Tooltip(bounds, label);
		if (!enabled || used || !pointerPressed || !Hover(bounds)) return;
		used = true;
		Main.mouseLeftRelease = false;
		SoundStyle? sound = SoundID.MenuTick;
		if (toggle.OnLeftClick(ref sound)) {
			toggle.CurrentState = (toggle.CurrentState + 1) % toggle.NumberOfStates;
			SoundEngine.PlaySound(sound);
		}
	}

	private void DrawHeldInventoryHint()
	{
		if (string.IsNullOrEmpty(heldHint) || InventoryUiTick >= heldHintExpires) return;
		int width = Math.Min(layout.Width, (int)(FontAssets.MouseText.Value.MeasureString(heldHint).X * .8f * layout.Scale + 12 * layout.Scale));
		int x = Math.Clamp(heldHintBounds.Center.X - width / 2, 0, Math.Max(0, layout.Width - width));
		Text(heldHint, new Rectangle(x, heldHintBounds.Bottom + (int)(4 * layout.Scale), width, (int)(28 * layout.Scale)), .8f);
	}
}
