using System;
using Microsoft.Xna.Framework;

namespace MobileJoystick;

internal static class MobileTitleLayout
{
	internal static readonly MobileInterfaceRegion[] Regions = {
		MobileInterfaceRegion.TitleSinglePlayer, MobileInterfaceRegion.TitleMultiplayer,
		MobileInterfaceRegion.TitleAchievements, MobileInterfaceRegion.TitleWorkshop,
		MobileInterfaceRegion.TitleSettings, MobileInterfaceRegion.TitleCredits, MobileInterfaceRegion.TitleExit
	};

	private static readonly Rectangle[] nativeBounds = new Rectangle[Regions.Length];
	private static Point screen;

	internal static void RecordBounds(int slot, Rectangle bounds, int width, int height)
	{
		var current = new Point(width, height);
		if (screen != current) {
			Array.Clear(nativeBounds);
			screen = current;
		}
		nativeBounds[slot] = bounds;
	}

	internal static Rectangle DefaultBounds(MobileInterfaceRegion region, int width, int height)
	{
		int slot = Array.IndexOf(Regions, region);
		if (slot < 0) return Rectangle.Empty;
		if (screen == new Point(width, height) && !nativeBounds[slot].IsEmpty) return nativeBounds[slot];
		float scale = Math.Min(width / 1280f, height / 576f);
		return new Rectangle((int)MathF.Round(width / 2f - 190 * scale),
			(int)MathF.Round((height - 576 * scale) / 2 + (158 + slot * 42) * scale),
			Math.Max(1, (int)MathF.Round(380 * scale)), Math.Max(1, (int)MathF.Round(38 * scale)));
	}

	internal static Rectangle Bounds(MobileInterfaceRegion region, int width, int height, MobileInterfaceLayoutProfile profile)
	{
		Rectangle defaults = DefaultBounds(region, width, height);
		return MobileInterfaceLayoutProfile.Transform(profile?.Get(region), defaults, defaults,
			new Rectangle(0, 0, width, height), new MobileInventoryLayout(width, height).SafeViewport);
	}
}
