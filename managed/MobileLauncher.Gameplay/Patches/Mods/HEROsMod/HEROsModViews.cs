using System;
using System.Reflection;
using Terraria.ModLoader;

namespace MobileJoystick;

public sealed partial class MobileExternalUiSystem
{
	private static void RegisterHEROsModViews()
	{
		if (ModLoader.TryGetMod("HEROsMod", out Mod hero)) {
			LoadHeroSearchFocus(hero);
			Type master = hero.Code.GetType("HEROsMod.UIKit.MasterView");
			FieldInfo root = master?.GetField("masterView", Flags);
			RegisterLegacyView(hero, "HEROsMod.UIKit.UIView", "HerosMod: UI", () => new[] { root?.GetValue(null) });
		}
	}
}
