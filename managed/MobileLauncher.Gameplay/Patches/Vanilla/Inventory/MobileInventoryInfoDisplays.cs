using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;
using Terraria.ModLoader;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	private static readonly FieldInfo InfoDisplaysField = typeof(InfoDisplayLoader).GetField("InfoDisplays", BindingFlags.Static | BindingFlags.NonPublic);
	private int infoPage;
	private static List<InfoDisplay> ActiveInfoDisplays() => InfoDisplaysField?.GetValue(null) is IEnumerable<InfoDisplay> displays
		? displays.Where(InfoDisplayLoader.Active).ToList() : new();

	internal static bool HasVisibleWorldInfo => ActiveInfoDisplays().Any(info => (uint)info.Type < Main.LocalPlayer.hideInfo.Length && !Main.LocalPlayer.hideInfo[info.Type]);

	private void DrawInfoToggles()
	{
		var active = ActiveInfoDisplays();
		const int pageSize = 12;
		int pages = System.Math.Max(1, (active.Count + pageSize - 1) / pageSize);
		infoPage = System.Math.Clamp(infoPage, 0, pages - 1);
		int count = System.Math.Min(pageSize, active.Count - infoPage * pageSize);
		for (int i = 0; i < count; i++) {
			InfoDisplay info = active[infoPage * pageSize + i];
			var element = layout.InfoToggle(i, count + (pages > 1 ? 1 : 0));
			Rectangle r = element;
			bool hidden = Main.LocalPlayer.hideInfo[info.Type];
			Texture2D icon = ModContent.Request<Texture2D>(info.Texture).Value;
			InventorySurface(r, "Tool", Color.White * .65f);
			float size = System.Math.Min(r.Width, r.Height) * .72f / System.Math.Max(icon.Width, icon.Height);
			if (!DrawElement(element, hidden ? Color.Gray : Color.White, "Tool")) Main.spriteBatch.Draw(icon, r.Center.ToVector2(), null, hidden ? Color.Gray : Color.White, 0, icon.Size() / 2, size, SpriteEffects.None, 0);
			Tooltip(r, info.DisplayName.Value + (hidden ? T("HiddenSuffix") : T("ShownSuffix")));
			if (Click(r)) Main.LocalPlayer.hideInfo[info.Type] = !hidden;
		}
		if (pages > 1 && TextButton(layout.InfoToggle(count, count + 1, page: true), ">")) infoPage = (infoPage + 1) % pages;
	}
}
