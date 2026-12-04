using System;
using Microsoft.Xna.Framework;

namespace MobileJoystick;

internal readonly struct MobileMenuLayout
{
	public readonly float Scale;
	public readonly Rectangle Panel;
	public readonly bool Settings;

	public MobileMenuLayout(int width, int height, bool settings, int pauseRows = 6, bool editing = false)
	{
		Settings = settings;
		float fit = Math.Min(width / 560f, height / 560f);
		Scale = Math.Min(MobileUiScale.Pixels(width, height), fit);
		int w = (int)((settings ? 536 : 336) * Scale);
		int h = (int)((settings ? 480 : 20 + 60 * Math.Clamp(pauseRows, 6, 8)) * Scale);
		Panel = new Rectangle((width - w) / 2, (height - h) / 2 + (settings ? (int)(10 * Scale) : 0), w, h);
		var region = settings ? MobileInterfaceRegion.SettingsMenu : MobileInterfaceRegion.PauseMenu;
		var profile = MobileTitleEditor.Draft ?? MobileMenuSystem.InterfaceLayoutDraft ?? MobileJoystickConfig.Instance?.InterfaceLayout;
		if (!editing && profile?.Has(region) == true) {
			var group = Rectangle.Union(Panel, Title);
			var placed = MobileInterfaceLayoutProfile.Transform(profile.Get(region), Panel, group, new Rectangle(0, 0, width, height));
			Scale *= placed.Width / (float)Math.Max(1, Panel.Width);
			Panel = placed;
		}
	}

	internal MobileMenuLayout(MobileMenuLayout original, float scale)
	{
		Panel = original.Panel;
		Settings = original.Settings;
		Scale = scale;
	}

	public Rectangle At(float x, float y, float width, float height) => new(
		Panel.X + (int)(x * Scale), Panel.Y + (int)(y * Scale),
		Math.Max(1, (int)(width * Scale)), Math.Max(1, (int)(height * Scale)));
	public Rectangle Title => At(Settings ? 113 : 34, -28, Settings ? 310 : 260, 44);
	public Rectangle Tab(int index) => At(20 + index * 62, 24, 62, 46);
	public Rectangle Viewport => At(12, 84, 512, 326);
	public Rectangle Row(int index, float scroll) => At(12, 84 + index * 52 - scroll, 502, 46);
	public Rectangle Back => At(12, 426, 174, 42);
	public Rectangle PauseButton(int index) => At(12, 12 + index * 60, 312, 54);
}
