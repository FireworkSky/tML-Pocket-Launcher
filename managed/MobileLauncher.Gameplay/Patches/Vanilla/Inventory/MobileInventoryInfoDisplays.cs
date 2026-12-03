using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;
using Terraria.GameContent;
using Terraria.ID;
using Terraria.ModLoader;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	private static readonly FieldInfo InfoDisplaysField = typeof(InfoDisplayLoader).GetField("InfoDisplays", BindingFlags.Static | BindingFlags.NonPublic);
	private const int InfoColumns = 6, InfoPageSize = 12;
	private bool infoPanelOpen;
	private int infoPage;
	private static List<InfoDisplay> ActiveInfoDisplays() => InfoDisplaysField?.GetValue(null) is IEnumerable<InfoDisplay> displays
		? displays.Where(InfoDisplayLoader.Active).ToList() : new();

	internal static bool HasVisibleWorldInfo => ActiveInfoDisplays().Any(info => (uint)info.Type < Main.LocalPlayer.hideInfo.Length && !Main.LocalPlayer.hideInfo[info.Type]);

	private void DrawInfoPhone()
	{
		var phone = layout.InfoPhone;
		InventoryButtonSurface(phone, infoPanelOpen ? "ToolSelected" : "SlotGreen", Color.White * .9f);
		if (!DrawElement(phone, Color.White, "InfoPhone"))
			MobileJoystickSystem.DrawItemIcon(Main.spriteBatch, ContentSamples.ItemsByType[ItemID.CellPhone], phone.Bounds.Center.ToVector2(),
				Math.Min(phone.Bounds.Width, phone.Bounds.Height) * .8f, Color.White);
		Tooltip(phone, T("LayoutInfoDisplays"));
		if (infoPanelOpen || !Click(phone)) return;
		CancelInventoryGesture();
		infoPage = 0;
		infoPanelOpen = true;
	}

	private void DrawInfoPanel()
	{
		var element = layout.InfoPanel;
		Rectangle panel = element;
		if (!DrawElement(element, Color.White, "Tool")) InventoryFrame(panel, "Tool", Color.White);
		// All cells move and scale with the panel, including their touch targets.
		Rectangle Cell(int x, int y, int w = 1) {
			int left = panel.Left + panel.Width * x / InfoColumns, top = panel.Top + panel.Height * y / 3;
			int gap = Math.Max(1, Math.Min(panel.Width / InfoColumns, panel.Height / 3) / 14);
			return new Rectangle(left + gap, top + gap, Math.Max(1, panel.Left + panel.Width * (x + w) / InfoColumns - left - 2 * gap),
				Math.Max(1, panel.Top + panel.Height * (y + 1) / 3 - top - 2 * gap));
		}
		var active = ActiveInfoDisplays();
		bool[] hidden = Main.LocalPlayer.hideInfo;
		active.RemoveAll(info => (uint)info.Type >= hidden.Length);
		int pages = Math.Max(1, (active.Count + InfoPageSize - 1) / InfoPageSize);
		infoPage = Math.Clamp(infoPage, 0, pages - 1);
		Text(T("LayoutInfoDisplays"), Cell(0, 0, pages > 1 ? 4 : 5));
		if (pages > 1 && TextButton(Cell(4, 0), $"{infoPage + 1}/{pages} >")) infoPage = (infoPage + 1) % pages;
		if (TextButton(Cell(5, 0), T("Close"))) { infoPanelOpen = false; return; }
		if (active.Count == 0) Text(T("InfoPhoneEmpty"), Cell(0, 1, InfoColumns));
		for (int i = 0; i < InfoPageSize && infoPage * InfoPageSize + i < active.Count; i++) {
			var info = active[infoPage * InfoPageSize + i];
			Rectangle r = Cell(i % InfoColumns, 1 + i / InfoColumns);
			bool off = hidden[info.Type];
			InventoryButtonSurface(r, off ? "Tool" : "ToolSelected", Color.White * (off ? .65f : .94f));
			Texture2D icon = ModContent.Request<Texture2D>(info.Texture).Value;
			float size = Math.Min(r.Width, r.Height) * .74f / Math.Max(icon.Width, icon.Height);
			Main.spriteBatch.Draw(icon, r.Center.ToVector2(), null, off ? Color.Gray : Color.White, 0, icon.Size() / 2, size, SpriteEffects.None, 0);
			Tooltip(r, info.DisplayName.Value + (off ? T("HiddenSuffix") : T("ShownSuffix")));
			if (Click(r)) hidden[info.Type] = !off;
		}
	}
}
