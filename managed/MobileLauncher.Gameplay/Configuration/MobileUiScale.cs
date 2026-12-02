using System;
using Terraria;

namespace MobileJoystick;

internal static class MobileUiScale
{
	// Center the mobile slider response at 100%. Higher values grow gently on a phone.
	internal static float Adjustment {
		get {
			float value = Math.Clamp(Main.UIScaleWanted, .5f, 2f);
			float upperRange = Math.Max(0f, value - 1.5f);
			return 1f + (value - 1f) * (value < 1f ? .30f : .15f) + .20f * upperRange;
		}
	}

	internal static float Pixels(int width, int height) => Math.Min(width / 1440f, height / 720f) * Adjustment;
}
