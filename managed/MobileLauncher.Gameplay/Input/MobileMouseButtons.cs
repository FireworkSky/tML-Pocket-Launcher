using System;
using Microsoft.Xna.Framework.Input;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal static class MobileMouseButtons
{
	[Flags]
	internal enum Buttons { None = 0, Left = 1, Right = 2, Middle = 4 }

	private static Buttons active, previous;

	internal static IDisposable Install()
		=> new Hook(typeof(Mouse).GetMethod(nameof(Mouse.GetState), Type.EmptyTypes),
			(Func<Func<MouseState>, MouseState>)ReadMouse);

	internal static void BeginFrame() { previous = active; active = Buttons.None; }
	internal static void Reset() { active = previous = Buttons.None; }

	private static MouseState ReadMouse(Func<MouseState> original) => Merge(original(), active);

	internal static MouseState Merge(MouseState state, Buttons buttons)
	{
		if (buttons == Buttons.None) return state;
		return new MouseState(state.X, state.Y, state.ScrollWheelValue,
			(buttons & Buttons.Left) != 0 ? ButtonState.Pressed : state.LeftButton,
			(buttons & Buttons.Middle) != 0 ? ButtonState.Pressed : state.MiddleButton,
			(buttons & Buttons.Right) != 0 ? ButtonState.Pressed : state.RightButton,
			state.XButton1, state.XButton2);
	}

	internal static void Apply(bool middle, bool both)
	{
		active = (middle ? Buttons.Middle : Buttons.None) | (both ? Buttons.Left | Buttons.Right : Buttons.None);
		if ((active | previous) == Buttons.None) return;
		PlayerInput.MouseInfo = Merge(PlayerInput.MouseInfo, active);
		if (((active | previous) & Buttons.Left) != 0)
			MergeTrigger("MouseLeft", "Mouse1", Buttons.Left, ref Main.mouseLeft, ref Main.mouseLeftRelease);
		if (((active | previous) & Buttons.Right) != 0)
			MergeTrigger("MouseRight", "Mouse2", Buttons.Right, ref Main.mouseRight, ref Main.mouseRightRelease);
		if (((active | previous) & Buttons.Middle) != 0)
			MergeTrigger("MouseMiddle", "Mouse3", Buttons.Middle, ref Main.mouseMiddle, ref Main.mouseMiddleRelease);
	}

	private static void MergeTrigger(string key, string mouseKey, Buttons button, ref bool mouseDown, ref bool release)
	{
		var triggers = PlayerInput.Triggers;
		bool synthetic = (active & button) != 0;
		bool down = synthetic || triggers.Current.KeyStatus[key];
		bool wasDown = (previous & button) != 0 || triggers.Old.KeyStatus[key];
		triggers.Current.KeyStatus[key] = mouseDown = down;
		triggers.JustPressed.KeyStatus[key] = down && !wasDown;
		triggers.JustReleased.KeyStatus[key] = !down && wasDown;
		if (synthetic) {
			release = !wasDown;
			if (!PlayerInput.MouseKeys.Contains(mouseKey)) PlayerInput.MouseKeys.Add(mouseKey);
			if (PlayerInput.CurrentProfile != null) {
				foreach (string binding in LauncherControlBindings.Resolve(mouseKey, PlayerInput.CurrentProfile.InputModes[InputMode.Keyboard].KeyStatus))
					if (binding.Contains('/')) MobileModKeybinds.Hold(binding);
			}
		} else if (!down) release = true;
	}
}
