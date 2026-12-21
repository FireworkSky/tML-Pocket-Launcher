using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal static partial class MobileJoystickInput
{
	private static readonly HashSet<MobileControlAction> lowerHudActions = new() {
		MobileControlAction.Jump, MobileControlAction.Grapple, MobileControlAction.Mount,
		MobileControlAction.TargetLockToggle, MobileControlAction.SmartCursor, MobileControlAction.Interact,
		MobileControlAction.AimModeToggle, MobileControlAction.UseItem, MobileControlAction.QuickPotions,
		MobileControlAction.Heal, MobileControlAction.Mana, MobileControlAction.Buff,
		MobileControlAction.Zoom, MobileControlAction.ZoomIn, MobileControlAction.ZoomOut
	};
	// Editable presets keep these slot IDs when players move or rebind a default button.
	private static readonly HashSet<string> lowerHudButtonIds = lowerHudActions
		.Select(action => "button-" + action).ToHashSet(StringComparer.Ordinal);

	private static bool DefaultInventoryButtonVisibility(string id, MobileControlAction action, bool mobileInventory,
		string modKeybind, MobileLauncherControl launcher, List<string> additional)
		=> MobileModKeybinds.ButtonKey(action, modKeybind, launcher) is string key && (InventoryModKey(key) || additional?.Exists(InventoryModKey) == true)
			|| action is MobileControlAction.EditCurrentPage || launcher?.String("keycode") == "ACTION_EditCurrentPage"
			|| action is MobileControlAction.PreviousHotbarSlot or MobileControlAction.NextHotbarSlot
			|| (id == null ? lowerHudActions.Contains(action) || action == MobileControlAction.Inventory && !mobileInventory
				: lowerHudButtonIds.Contains(id) || id == "button-Inventory" && !mobileInventory);

	private static bool InventoryModKey(string key) => key is "ImproveGame/MasterControl" or "ImproveGame/HugeInventory" or "RecipeBrowser/ToggleRecipeBrowser";

	private static bool DefaultInventoryStickVisibility(string id)
		=> id is null or "joystick-move" or "joystick-aim";

	internal static bool InventoryVisibilitySetting(MobileCustomControl control)
	{
		if (control.ShowInInventory is bool visible) return visible;
		if (control.Kind == MobileCustomControlKind.Joystick && control.Launcher == null && control.JoystickRole != MobileJoystickRole.Grapple)
			return DefaultInventoryStickVisibility(control.Id);
		return DefaultInventoryButtonVisibility(control.Id, control.Action, MobileInventorySystem.Enabled,
			control.Kind == MobileCustomControlKind.Button ? control.ModKeybind : null,
			control.Kind == MobileCustomControlKind.Button ? control.Launcher : null, control.AdditionalModKeybinds);
	}

	// A mod can suppress the hotbar layer without hiding the rest of the HUD.
	private static bool HotbarVisible => MobileJoystickSystem.MobileHotbarDrawn && !Main.playerInventory
		&& !Main.mapFullscreen && !Main.hideUI && !ControlsHidden;

	internal static bool ShowOnInventoryOverlay(MobileControlButton button)
		=> !ControlsHidden && !MobileKeyboardButton.IsDedicated(button)
			&& (!button.PartOfHotbar || HotbarVisible || Main.playerInventory && !MobileInventorySystem.Active && button.Action == MobileControlAction.Inventory)
			&& (button.Launcher?.Flag("isVisible", true) ?? true)
			&& (button.ShowInInventory ?? DefaultInventoryButtonVisibility(button.Id, button.Action, MobileInventorySystem.Active,
				button.ModKeybind, button.Launcher, button.CustomControl?.AdditionalModKeybinds));

	internal static bool IsButtonAvailable(MobileControlButton button, bool hotbarScheduled = false)
	{
		if (MobileKeyboardButton.IsDedicated(button)) return false; // Drawn and captured above menus as well as gameplay.
		if (ControlsHidden && !IsControlVisibilityToggle(button)) return false;
		if (InventoryGameplayControls || ShowNpcControls) return ShowOnInventoryOverlay(button);
		if (button.PartOfHotbar && !HotbarVisible && !hotbarScheduled && !MobileMenuSystem.DrawingEditorHud) return false;
		if (MobileChatSystem.BlocksControl(button.Center) && button.Action != MobileControlAction.Chat) return false;
		if (button.Launcher != null) return button.Launcher.Flag("isVisible", true) && !Main.mapFullscreen && !MobileInventorySystem.BlocksControl(button.Center);
		if (Main.mapFullscreen) return button.Action is MobileControlAction.Chat or MobileControlAction.Map or MobileControlAction.MapStyle
			or MobileControlAction.ZoomIn or MobileControlAction.ZoomOut;
		return !MobileInventorySystem.BlocksControl(button.Center);
	}

	internal static bool IsStickAvailable(MobileControlStick stick)
	{
		if (ControlsHidden || stick.Radius <= 0f) return false;
		return !(InventoryGameplayControls || ShowNpcControls)
			|| (stick.ShowInInventory ?? DefaultInventoryStickVisibility(stick.Id));
	}

	private static bool IsControlVisibilityToggle(MobileControlButton button)
		=> button.Action == MobileControlAction.ToggleGameControls
			|| button.Action == MobileControlAction.RadialMenu && button.RadialActions?.Contains(MobileControlAction.ToggleGameControls) == true
			|| button.Launcher != null && LauncherControlBindings.ControlKeys(button.Launcher.Data)
				.Any(key => key == "ACTION_ToggleGameControls");

	internal static bool InventoryGameplayControls => Main.playerInventory && Main.LocalPlayer.talkNPC < 0 && CanShowPanelControls;

	internal static bool ShowNpcControls => !Main.gameMenu && Main.hasFocus && Main.LocalPlayer.talkNPC >= 0
		&& CanShowPanelControls;

	private static bool CanShowPanelControls => !Main.gameMenu && !Main.hideUI
		&& !Main.mapFullscreen && !Main.ingameOptionsWindow && !Main.inFancyUI && !Main.editChest && !Main.editSign
		&& !Main.hairWindow && !Main.CreativeMenu.Enabled && !Main.LocalPlayer.creativeInterface
		&& (!Main.LocalPlayer.tileEntityAnchor.InUse || MobileInventorySystem.Active)
		&& !Main.LocalPlayer.dead && !Main.LocalPlayer.ghost && !PlayerInput.UsingGamepad && !AutoHiddenForKeyboardMouse
		&& !MobileMenuSystem.EditingInterfaceLayout && !MobileMenuSystem.EditingCustomControls
		&& MobileJoystickConfig.Instance?.EnableMobileControls == true;

	internal static bool ShouldUseControls(MobileJoystickConfig config)
	{
		if (config == null || !config.EnableMobileControls || PlayerInput.UsingGamepad || StargazingTouch.Active || AutoHiddenForKeyboardMouse) {
			return false;
		}

		if (Main.dedServ || Main.gameMenu || !Main.hasFocus || Main.myPlayer < 0 || Main.myPlayer >= Main.maxPlayers) {
			return false;
		}

		Player player = Main.LocalPlayer;
		if (!player.active || player.dead || player.ghost) {
			return false;
		}

		if ((player.talkNPC >= 0 ? !ShowNpcControls : Main.playerInventory && !InventoryGameplayControls)
			|| Main.editSign || Main.editChest || Main.ingameOptionsWindow || Main.inFancyUI) {
			return false;
		}

		return true;
	}

	internal static MobileControlLayout CreateLayout(MobileJoystickConfig config)
	{
		MobileControlLayout layout = Main.mapFullscreen ? CreateMapLayout(config)
			: MobileJoystickLayout.CreateControlsLayout(config, PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);
		if (!ControlsHidden || layout.Buttons.Any(IsControlVisibilityToggle)) return layout;
		MobileHotbarLayout hotbar = MobileJoystickLayout.CreateHotbarLayout(config);
		Rectangle restoreBounds = hotbar.SettingsButton;
		if (restoreBounds.IsEmpty) restoreBounds = hotbar.GetSlot(0);
		MobileControlButton restore = new(MobileControlAction.ToggleGameControls, "Settings", restoreBounds.Center.ToVector2(), restoreBounds.Width * .5f);
		return new MobileControlLayout(layout.JoystickCenter, layout.JoystickRadius, layout.AttackCenter, layout.AttackRadius,
			layout.Buttons.Append(restore).ToArray(), layout.Scale, layout.Sticks);
	}
}
