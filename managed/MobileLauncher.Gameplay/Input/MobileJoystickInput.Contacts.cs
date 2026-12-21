using System.Collections.Generic;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal static partial class MobileJoystickInput
{
	// Compare passes first. Within a pass the last button wins, then the last
	// stick. Only a new press is tested; a drag keeps its original owner.
	private static (MobileControlButton? Button, MobileControlStick? Stick) TopControlAt(Vector2 point, MobileControlLayout layout)
	{
		if (Main.hideUI || MobileInventorySystem.LoadoutPickerOpen || MobileInventorySystem.HotbarDetailsContains(point)
			|| MobileChatSystem.IsOpen && MobileChatSystem.BlocksControl(point)) return default;
		int highest = -1;
		(MobileControlButton? Button, MobileControlStick? Stick) best = default;
		for (int i = layout.Buttons.Length - 1; i >= 0; i--) {
			var button = layout.Buttons[i];
			if (!button.Contains(point) || !IsButtonAvailable(button)) continue;
			int order = MobileExternalUiSystem.ControlOrder(button.Id);
			if (order == int.MaxValue) return (button, null);
			if (order <= highest) continue;
			best = (button, null);
			highest = order;
		}
		for (int i = layout.Sticks.Count - 1; i >= 0; i--) {
			var stick = layout.Sticks[i];
			if (stick.Role is not (MobileJoystickRole.Move or MobileJoystickRole.Aim) || !IsStickAvailable(stick)
				|| Vector2.DistanceSquared(point, stick.Center) > stick.Radius * stick.Radius) continue;
			int order = MobileExternalUiSystem.ControlOrder(stick.Id);
			if (order <= highest) continue;
			best = (null, stick);
			highest = order;
		}
		return highest < 0 || MobileExternalUiSystem.CoversControl(point, highest) ? default : best;
	}

	private static bool ForegroundControlAt(Vector2 point, MobileControlLayout layout)
		=> TopControlAt(point, layout) is { Button: not null } or { Stick: not null };

	// Scrollbars poll before CaptureButtons. Hit-test the same DOWN point here,
	// then rely on the captured finger ID for the rest of the gesture.
	internal static bool StartsOnHudControl(MobileTouchContact touch)
	{
		var config = MobileJoystickConfig.Instance;
		if (touch.State != TouchPhase.Pressed || !ShouldUseControls(config) || !config.EnableTouchInput) return false;
		var point = touch.Position;
		var layout = CreateLayout(config);
		return ForegroundControlAt(point, layout)
			|| MobileExternalUiSystem.HotbarAbovePanels(point);
	}

	internal static bool ButtonOwnsContact(int id) => buttonOwners.ContainsKey(id);
	private static bool IsCapturedButton(int id, MobileControlButton button) => buttonOwners.TryGetValue(id, out var owner)
		&& owner.Id == button.Id && owner.Action == button.Action && (owner.Id != null || owner.Center == button.Center);

	private static void CaptureButtons()
	{
		foreach (int id in buttonOwners.Keys)
			if (!HasContactId(id)) buttonOwners.Remove(id);
		foreach (var contact in Contacts) {
			if (contact.State != TouchPhase.Pressed || MobileInventorySystem.OwnsContact(contact.Id)
				|| MobileNpcDialogSystem.OwnsContact(contact.Id) || MobileChatSystem.OwnsContact(contact.Id)) continue;
			buttonOwners.Remove(contact.Id);
			if (TopControlAt(contact.Position, Layout).Button is { } button) buttonOwners[contact.Id] = button;
		}
	}

	public static bool ContactBelongsToControl(MobileTouchContact contact)
	{
		if (MobileInventorySystem.OwnsContact(contact.Id) || MobileNpcDialogSystem.OwnsContact(contact.Id)) return false;
		if (ButtonOwnsContact(contact.Id) || npcHudContacts.Contains(contact.Id)) return true;
		if (MobileChatSystem.OwnsContact(contact.Id)) return true;
		if (MobileCalamityUiSystem.OwnsContact(contact.Id)) return true;
		if (EnabledThisFrame && (IsGrappleContact(contact.Id) || IsInteractContact(contact.Id))) return true;
		if (EnabledThisFrame && IsRadialContact(contact.Id)) return true;
		if (!EnabledThisFrame) return false;
		if (joystickFingerId == contact.Id || attackFingerId == contact.Id) return true;
		if (contact.IsReleased || MobileNpcDialogSystem.ContainsPoint(contact.Position) || MobileInventorySystem.BlocksControl(contact.Position)
			|| MobileExternalUiSystem.BlocksInventory(contact.Position)) return false;
		return HitsDirectControl(contact, Layout);
	}

	internal static bool StartsOnDirectControl(MobileTouchContact contact, bool pointerControlsOnly = false)
	{
		var config = MobileJoystickConfig.Instance;
		if (!ShouldUseControls(config) || !config.EnableTouchInput) return false;
		var layout = CreateLayout(config);
		if ((!Main.drawingPlayerChat || MobileChatSystem.IsOpen)
			&& ForegroundControlAt(contact.Position, layout)) return true;
		if (MobileExternalUiSystem.HitsModPopup(contact.Position)) return false;
		if (MobileInventorySystem.OwnsContact(contact.Id) || MobileNpcDialogSystem.OwnsContact(contact.Id)
			|| MobileChatSystem.OwnsContact(contact.Id)) return false;
		if (MobileInventorySystem.HotbarDetailsContains(contact.Position)) return !pointerControlsOnly;
		if (ShowNpcControls && HitsHudControl(contact.Position, layout)) return true;
		return !MobileInventorySystem.BlocksControl(contact.Position) && !MobileNativeInventorySlots.Contains(contact.Position)
			&& !MobileChatSystem.BlocksControl(contact.Position) && !MobileNpcDialogSystem.ContainsPoint(contact.Position)
			&& !MobileExternalUiSystem.BlocksInventory(contact.Position) && HitsDirectControl(contact, layout);
	}

	internal static bool NpcHudCovers(Vector2 point) => ShowNpcControls && HitsHudControl(point, CreateLayout(MobileJoystickConfig.Instance));

	internal static bool PanelBlocksHudContact(MobileTouchContact contact) => MobileInventorySystem.OwnsContact(contact.Id)
		|| MobileNpcDialogSystem.OwnsContact(contact.Id) || !ButtonOwnsContact(contact.Id)
			&& (ShowNpcControls ? !npcHudContacts.Contains(contact.Id) : MobileInventorySystem.BlocksControl(contact.Position));

	private static bool HitsHudControl(Vector2 point, MobileControlLayout layout)
	{
		if (MobileCalamityUiSystem.HitsInteractivePanel(point)) return false;
		return ForegroundControlAt(point, layout);
	}

	private static bool HitsDirectControl(MobileTouchContact contact, MobileControlLayout layout)
	{
		if (MobileMinimapSystem.HitsButton(contact.Position) || HitsHudControl(contact.Position, layout)) return true;
		return VisibleHotbarSlotAt(contact.Position);
	}

	internal static bool VisibleHotbarSlotAt(Vector2 point) => HotbarVisible && HitsHotbarSlot(
		MobileJoystickLayout.CreateHotbarLayout(MobileJoystickConfig.Instance), point.ToPoint());

	private static bool HitsHotbarSlot(MobileHotbarLayout hotbar, Point point)
	{
		for (int i = 0; i < MobileHotbarLayout.SlotCount; i++)
			if (hotbar.GetSlot(i).Contains(point)) return true;
		return false;
	}

	private static void ReadTouchContacts(MobileJoystickConfig config)
	{
		currentTouchFingerIds.Clear();
		if (config.EnableTouchInput) {
			List<MobileTouchContact> touches = MobileTrackpad.Enabled ? MobileTrackpad.ControlContacts : MobileTouchInput.GetState();
			for (int i = 0; i < touches.Count; i++) {
				MobileTouchContact touch = touches[i];
				TouchPhase state = touch.State;
				Vector2 position = touch.Position;
				if (state is TouchPhase.Pressed or TouchPhase.Moved) {
					currentTouchFingerIds.Add(touch.Id);
					// A render-only poll may advance Pressed to Moved; catch-up
					// updates may also read the same Pressed sample more than once.
					state = touchFingerIds.Contains(touch.Id) ? TouchPhase.Moved : TouchPhase.Pressed;
				}
				Contacts.Add(new MobileTouchContact(touch.Id, position, state));
			}
		}
		touchFingerIds.Clear();
		touchFingerIds.UnionWith(currentTouchFingerIds);

		bool mouseLeft = Main.hasFocus && PlayerInput.MouseInfo.LeftButton == Microsoft.Xna.Framework.Input.ButtonState.Pressed;
		if (!mouseLeft) waitForMouseRelease = false;
		// The launcher maps a real touch to MouseInfo.LeftButton. Do not add it twice,
		// or let that synthetic hold become a fallback finger after touch-up.
		if (config.EnableTouchInput && MobileTouchInput.HasRawContacts && mouseLeft) waitForMouseRelease = true;
		bool fallbackDown = !MobileTrackpad.Enabled && !MobileTouchInput.UsingKeyboardMouse && config.EnableMouseFallback && mouseLeft && !waitForMouseRelease && Contacts.Count == 0;
		if (fallbackDown || mouseWasDown) {
			var mouse = PlayerInput.MouseInfo;
			var state = !fallbackDown ? TouchPhase.Released : mouseWasDown ? TouchPhase.Moved : TouchPhase.Pressed;
			Vector2 position = new Vector2(mouse.X, mouse.Y);
			Contacts.Add(new MobileTouchContact(MouseContactId, position, state));
		}
		mouseWasDown = fallbackDown;
	}

	private static void UpdateFingerAssignments()
	{
		if (ControlsHidden) {
			joystickFingerId = attackFingerId = int.MinValue;
			activeMoveStick = activeAimStick = default;
			MoveKnobOffset = JoystickVector = AttackKnobOffset = Vector2.Zero;
			AttackHeld = AttackJustPressed = false;
			ResetTouchAim();
			return;
		}
		bool joystickStillDown = false;
		bool attackStillDown = false;

		foreach (MobileTouchContact contact in Contacts) {
			if (contact.IsReleased || IsRadialContact(contact.Id) || IsGrappleContact(contact.Id) || IsInteractContact(contact.Id)
				|| MobileInventorySystem.OwnsContact(contact.Id) || MobileNpcDialogSystem.OwnsContact(contact.Id)) {
				continue;
			}

			if (contact.Id == joystickFingerId) {
				joystickStillDown = TryRefreshActiveStick(ref activeMoveStick) && IsStickAvailable(activeMoveStick);
			}

			if (contact.Id == attackFingerId) {
				attackStillDown = TryRefreshActiveStick(ref activeAimStick) && IsStickAvailable(activeAimStick);
			}
		}

		if (!joystickStillDown) {
			joystickFingerId = int.MinValue;
			activeMoveStick = default;
		}

		if (!attackStillDown) {
			gridAim = default;
			attackFingerId = int.MinValue;
			activeAimStick = default;
			ResetTouchAim(keepMotion: true);
		}

		foreach (MobileTouchContact contact in Contacts) {
			if (contact.IsReleased) {
				continue;
			}

			if (contact.State != TouchPhase.Pressed || ButtonOwnsContact(contact.Id) || IsRadialContact(contact.Id) || IsGrappleContact(contact.Id) || IsInteractContact(contact.Id) || contact.Id == joystickFingerId || contact.Id == attackFingerId
				|| PanelBlocksHudContact(contact)) continue;

			if (TopControlAt(contact.Position, Layout).Stick is { } stick) {
                if (stick.Role == MobileJoystickRole.Move && joystickFingerId == int.MinValue) {
                    joystickFingerId = contact.Id;
                    activeMoveStick = stick;
                    HasAnyControlTouch = true;
                }
                if (stick.Role == MobileJoystickRole.Aim && attackFingerId == int.MinValue) {
                    attackFingerId = contact.Id;
                    activeAimStick = stick;
                    // A press on the central knob recenters input for this drag
                    // only. A press farther out aims immediately.
                    Vector2 press = contact.Position - stick.Center;
                    float knob = stick.Radius * (24f / 73f);
                    aimPressOffset = LimitStickRange && press.LengthSquared() <= knob * knob ? press : Vector2.Zero;
                    HasAnyControlTouch = true;
                }
            }
		}
	}

	private static bool TouchesStick(MobileTouchContact contact)
        => TouchesStick(contact.Position, Layout);

    private static bool TouchesStick(Vector2 point, MobileControlLayout layout)
    {
        if (layout.Sticks == null) return false;
        foreach (var stick in layout.Sticks)
            if ((stick.Role is MobileJoystickRole.Move or MobileJoystickRole.Aim) && IsStickAvailable(stick)
                && Vector2.DistanceSquared(point, stick.Center) <= stick.Radius * stick.Radius) return true;
        return false;
    }

	private static bool TouchesAnyControl(MobileTouchContact contact)
    {
		if (launcherGestures.ContainsKey(contact.Id) || IsGrappleContact(contact.Id) || IsInteractContact(contact.Id)) return true;
		if (TouchesStick(contact)) return true;
		foreach (MobileControlButton button in Layout.Buttons)
			if (IsButtonAvailable(button) && button.Contains(contact.Position)) return true;
        return false;
    }
}
