using System;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input.Touch;
using Terraria;
using Terraria.ModLoader;

namespace MobileJoystick;

internal sealed class StargazingTouch : MobileSystem
{
	private static Func<bool> isActive;
	private static Func<Vector2> getOffset;
	private static Action<Vector2> setOffset;
	private static int finger = -1;
	private static Vector2 origin, last;
	private static bool dragging, releaseTap;

	internal static bool Active => isActive != null && !Main.gameMenu && Main.hasFocus
		&& MobileJoystickConfig.Instance is { EnableMobileControls: true, EnableTouchInput: true } && isActive();

	public override void PostSetupContent()
	{
		if (!ModLoader.TryGetMod("NoxusBoss", out var mod)) return;
		var scene = mod.Code.GetType("NoxusBoss.Core.World.GameScenes.Stargazing.StargazingScene");
		var active = scene?.GetProperty("IsActive");
		var offset = scene?.GetProperty("ViewOffset");
		if (active?.PropertyType != typeof(bool) || active.GetMethod?.IsStatic != true ||
			offset?.PropertyType != typeof(Vector2) || offset.GetMethod?.IsStatic != true || offset.SetMethod?.IsStatic != true) return;
		getOffset = offset.GetMethod.CreateDelegate<Func<Vector2>>();
		setOffset = offset.SetMethod.CreateDelegate<Action<Vector2>>();
		isActive = active.GetMethod.CreateDelegate<Func<bool>>();
	}

	internal static (Vector2 Position, bool Pressed)? Sample()
	{
		if (!Active) {
			Reset();
			return null;
		}
		var display = new Vector2(Math.Max(1, TouchPanel.DisplayWidth), Math.Max(1, TouchPanel.DisplayHeight));
		var viewport = Main.instance.GraphicsDevice.Viewport;
		return ReadGesture(MobileTouchInput.GetState(), Math.Max(4f, Math.Min(display.X, display.Y) * .008f),
			new Vector2(viewport.Width, viewport.Height) / display);
	}

	private static (Vector2 Position, bool Pressed)? ReadGesture(TouchCollection touches, float slop, Vector2 scale)
	{
		// The scene selects on mouse-up. Send a tap as two samples at its target,
		// and keep the button released throughout a pan.
		(Vector2, bool)? result = releaseTap ? (last, false) : null;
		releaseTap = false;
		foreach (var touch in touches) {
			if (finger < 0 && touch.State == TouchLocationState.Pressed) {
				finger = touch.Id;
				origin = last = touch.Position;
				dragging = false;
			}
			if (touch.Id != finger) continue;
			dragging |= Vector2.DistanceSquared(origin, touch.Position) >= slop * slop;
			if (dragging && touch.Position != last) {
				// NoxusBoss draws selectable objects at ViewOffset * 1.5 and
				// clamps ViewOffset in its own camera update before drawing.
				setOffset(getOffset() + (touch.Position - last) * scale / 1.5f);
				last = touch.Position;
			}
			if (touch.State == TouchLocationState.Released) {
				finger = -1;
				last = touch.Position;
				releaseTap = !dragging;
				return (last, releaseTap);
			}
			return result ?? (touch.Position, false);
		}
		finger = -1;
		return result ?? (touches.Count > 0 ? (last, false) : null);
	}

	private static void Reset()
	{
		finger = -1;
		dragging = releaseTap = false;
	}

	public override void OnWorldUnload() => Reset();
	public override void Unload()
	{
		isActive = null;
		getOffset = null;
		setOffset = null;
		Reset();
	}
}
