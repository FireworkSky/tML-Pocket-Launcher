using System;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal static partial class MobileJoystickInput
{
	private static bool TryRefreshActiveStick(ref MobileControlStick active)
	{
		if (Layout.Sticks == null) return false;
		foreach (MobileControlStick stick in Layout.Sticks) {
			if (active.Id != null ? stick.Id == active.Id : stick.Id == null && stick.Role == active.Role) {
				active = stick;
				return true;
			}
		}
		return false;
	}

	internal static Vector2 StickOffset(Vector2 delta, float radius)
	{
		Vector2 offset = delta / radius;
		return offset.LengthSquared() > 1f ? Vector2.Normalize(offset) : offset;
	}

	internal static bool PastStickThreshold(Vector2 offset, float threshold) => offset.LengthSquared() > threshold * threshold;

	private const float StickUseThreshold = .40f;

	private static bool LimitStickRange => MobileJoystickConfig.Instance?.LimitCursorRange == true;
	private static MobileStickRange StickRange(bool smart) => new(Main.LocalPlayer, smart,
		IsActionDown(MobileControlAction.AutoSelect) || PreviousActions.Contains(MobileControlAction.AutoSelect));

	private static Vector2 MoveStickAimPosition()
	{
		var config = MobileJoystickConfig.Instance;
		bool smart = SmartCursorEnabled;
		Vector2 axis = StickOffset(MoveKnobOffset * (smart ? config.CursorSensitivity : config.CrosshairSensitivity), 1f);
		Vector2 origin = MobileWorldInteraction.ToScreen(Main.LocalPlayer.MountedCenter);
		if (config.LimitCursorRange) return StickRange(smart).DirectionTarget(origin, axis);
		CursorBounds(out var min, out var max);
		return MobileStickMotion.RayTarget(origin, axis * config.AimDistance * Main.GameViewMatrix.Zoom.X, min, max);
	}

	private static Vector2 aimPressOffset;
	private static Vector2? activeStickOffset;
	// World pixels, independent of the contact ID so a new press can turn mid-glide.
	private static Vector2 smartStickOffset;

	private static void ResetStickMotion()
	{
		gridAim = default;
		weaponAim = default;
		weaponOffset = null;
		smartStickOffset = Vector2.Zero;
		precisionAimFinger = int.MinValue;
	}

	// Publish after the world tap pass so a new finger, UI or lock always wins.
	internal static void PublishWeaponPointer()
	{
		if (!weaponOffset.HasValue) return;
		if (MobileWorldInteraction.ScreenAimActive || MobileWorldInteraction.OwnsWorldPress
			|| MobileWorldInteraction.UsesRightTrigger && !AimRightClickHeld
			|| MobileInventorySystem.WorldUseHeld || MobileExternalUiSystem.BlocksWorldClickThrough
			|| !AimStickHeld && (HasExplicitTouchAim || ItemUseControlHeld)) {
			weaponOffset = null;
			weaponAim = default;
			return;
		}
		if (WeaponPointer is { } point) MobileMouseButtons.PositionPointer(point);
	}

	private static void ReleaseStickMotion(bool releasedStickThisFrame)
	{
		if (AimOnlyMode || ControlsHidden || !CanUseWorldItem || launcherCursorActive || HasInteractAim || GrappleOwnsCursor
			|| MobileWorldInteraction.DirectUseHeld || MobileWorldInteraction.AimOnlyTouchHeld && !releasedStickThisFrame) {
			ResetStickMotion();
			return;
		}
		if (SmartCursorEnabled && !AimOnlyWorld) {
			if (smartStickOffset == Vector2.Zero || IsActionDown(PrimaryButton)) return;
			if (LimitStickRange) {
				if (!releasedStickThisFrame && !PreviousActions.Contains(PrimaryButton))
					smartStickOffset = MobileStickMotion.Truncate(smartStickOffset * (StickRange(true).WholeScreen ? .95f : .81f));
			} else smartStickOffset = MobileStickMotion.Recenter(smartStickOffset);
		} else smartStickOffset = Vector2.Zero;
		// Precision aim stays at the last displayed point. Only smart aim recenters.
	}

	// The native and styled pads draw the knob with different maximum travel.
	private static float AimKnobTravel => AimStick.Appearance is { GameSurface: false } && string.IsNullOrEmpty(AimStick.CustomTexture) ? .75f : .46f;

	private static Vector2 AdvanceStickCursor(Vector2 fingerDelta, Vector2 padCenter, float padRadius,
		Vector2 origin, out Vector2 target)
	{
		var config = MobileJoystickConfig.Instance;
		bool smart = SmartCursorEnabled;
		float sensitivity = smart ? config.CursorSensitivity : config.CrosshairSensitivity;
		Vector2 delta = MobileStickMotion.Displacement(fingerDelta, sensitivity);
		target = origin;
		if (AimOnlyMode) {
			// Relative movement across repeated drags. Neither a new press nor release moves the cross.
			Vector2 step = precisionAimFinger == attackFingerId ? delta - precisionAimAnchor : Vector2.Zero;
			precisionAimFinger = attackFingerId;
			precisionAimAnchor = delta;
			Vector2 point = AimOnlyCursor + step;
			if (!config.LimitCursorRange) return ClampItemCursor(point);
			var range = StickRange(false);
			point = range.Clamp(point);
			activeStickOffset = range.Offset(point);
			return point;
		}
		if (config.LimitCursorRange) {
			var range = StickRange(smart);
			Vector2 offset = smart ? smartStickOffset : activeStickOffset ?? parkedStickOffset ?? range.Offset(AimOnlyCursor);
			offset = range.Advance(offset, fingerDelta, padRadius, smart, sensitivity, out target);
			activeStickOffset = offset;
			smartStickOffset = smart ? offset : Vector2.Zero;
			return range.Screen(offset);
		}
		activeStickOffset = null;
		CursorBounds(out Vector2 min, out Vector2 max);
		float zoom = Main.GameViewMatrix.Zoom.X;
		Vector2 current = KeepPrecisionAim ? AimOnlyCursor
			: smart ? origin + smartStickOffset * zoom : hasTouchAimPosition ? BaseTouchAimPosition : origin;
		Vector2 size = new(PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);
		bool grid = GridAimItem(Main.LocalPlayer.HeldItem);
		if (grid || HeldCategory is AimCategory.Tool or AimCategory.Placeable) {
			if (gridAim.HoldCenter(fingerDelta / padRadius, attackFingerId)) return current;
		} else gridAim = default;
		if (grid && KeepPrecisionAim) {
			target = MobileGridAim.Target(fingerDelta, padCenter, padRadius, config.CrosshairSensitivity, origin, size, min, max);
		} else {
			delta = MobileStickMotion.ExtendThrow(delta, fingerDelta, padCenter, padRadius, size, origin, min, max);
			target = smart ? MobileStickMotion.RayTarget(origin, delta, min, max) : Vector2.Clamp(origin + delta, min, max);
		}
		Vector2 next = Vector2.Clamp(MobileStickMotion.Follow(current, target), min, max);
		smartStickOffset = smart ? (next - origin) / zoom : Vector2.Zero;
		return next;
	}

	private static int precisionAimFinger = int.MinValue;
	private static Vector2 precisionAimAnchor;

	private static void UpdateAnalogControls()
	{
		foreach (var contact in Contacts) {
			if (contact.IsReleased) continue;
			Vector2 axis;
			if (contact.Id == joystickFingerId) {
				axis = (contact.Position - MoveStick.Center) / MoveStick.Radius;
				MoveKnobOffset = StickOffset(axis, 1f);
				bool move = PastStickThreshold(MoveKnobOffset, StickUseThreshold);
				JoystickVector = move ? Vector2.Normalize(MoveKnobOffset) * Math.Max(.65f, MoveKnobOffset.Length()) : Vector2.Zero;
				HasAnyControlTouch = true;
				continue;
			}
			if (contact.Id != attackFingerId) continue;
			Vector2 sample = MobileTouchInput.TryGetAimMotion(attackFingerId, out var latest) ? latest : contact.Position;
			Vector2 fingerDelta = sample - AimStick.Center;
			axis = fingerDelta / AimStick.Radius;
			float travel = AimKnobTravel;
			// RAL draws in pad-radius units; native textures draw in knob-travel units.
			AttackKnobOffset = StickOffset(axis, travel) * (travel == .75f ? travel : 1f);
			if (LimitStickRange) {
				fingerDelta -= aimPressOffset;
				axis = fingerDelta / AimStick.Radius;
			}
			HasAnyControlTouch = true;
			Vector2 origin = MobileWorldInteraction.ToScreen(Main.LocalPlayer.MountedCenter);
			touchAimPosition = AdvanceStickCursor(fingerDelta, AimStick.Center, AimStick.Radius, origin, out var target);
			previousAimOrigin = origin;
			if (!AimOnlyMode) {
				if (FullWeaponCursor) {
					// The previous marker can still be on the opposite side during a reversal.
					// Fire depends on finger travel even if a short reach clips the target.
					var config = MobileJoystickConfig.Instance;
					Vector2 trigger = config.LimitCursorRange ? MobileStickMotion.Displacement(fingerDelta,
						SmartCursorEnabled ? config.CursorSensitivity : config.CrosshairSensitivity) : target - origin;
					float zoom = Main.GameViewMatrix.Zoom.X;
					AttackHeld = MobileStickMotion.BeyondFireRadius(trigger, zoom);
					if (AttackHeld) weaponAim.Set((target - origin) / zoom, Main.LocalPlayer.HeldItem.type);
				} else {
					float deadZone = NonWeaponUseDeadZone(Main.LocalPlayer.HeldItem);
					AttackHeld = axis.LengthSquared() >= deadZone * deadZone;
				}
			}
			hasTouchAimPosition = true;
			if (AimOnlyWorld || KeepPrecisionAim) {
				parkedCursor = touchAimPosition;
				parkedStickOffset = LimitStickRange ? activeStickOffset : null;
			}
		}
		if (!AimOnlyMode || !AimStickHeld) precisionAimFinger = int.MinValue;
	}

	// Launcher mouse controls use their own free cursor and sensitivity.
	private static void InitializeTouchAim(Vector2 contactPosition)
	{
		Vector2 origin = MobileWorldInteraction.ToScreen(Main.LocalPlayer.MountedCenter);
		touchAimPosition = origin + (contactPosition - AimStick.Center) * MobileJoystickConfig.Instance.CursorSensitivity;
		previousAimOrigin = origin;
		hasTouchAimPosition = true;
	}

	private static void ResetTouchAim(bool keepMotion = false)
	{
		if (!keepMotion) ResetStickMotion();
		MobileInteractionTarget.Reset();
		activeStickOffset = null;
		touchAimPosition = Vector2.Zero;
		previousAimOrigin = null;
		hasTouchAimPosition = false;
	}
}
