using System;
using System.Collections.Generic;
using System.Reflection;
using Terraria.ModLoader;

namespace MobileJoystick;

public sealed partial class MobileExternalUiSystem
{
	private static void RegisterCheatSheetViews()
	{
		if (ModLoader.TryGetMod("CheatSheet", out Mod cheat)) {
			Type view = cheat.Code.GetType("CheatSheet.UI.UIView");
			var roots = new List<FieldInfo>();
			if (view != null) foreach (FieldInfo field in cheat.GetType().GetFields(Flags))
				if (!field.IsStatic && view.IsAssignableFrom(field.FieldType)) roots.Add(field);
			RegisterLegacyView(cheat, "CheatSheet.UI.UIView", "CheatSheet: All Cheat Sheet", () => {
				var result = new List<object>();
				foreach (FieldInfo field in roots) if (field.GetValue(cheat) is object root) result.Add(root);
				Type config = cheat.Code.GetType("CheatSheet.Menus.ConfigurationTool");
				if (config?.GetField("configurationWindow", Flags)?.GetValue(null) is object window) result.Add(window);
				return result;
			});
		}
	}
}
