using System;
using Microsoft.Xna.Framework;
using Terraria;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	// Physical screen pixels, shared by the native Fargo controls and the launcher slot.
	internal static Rectangle CoinAmmoUtilitySlot(MobileInventoryLayout layout, int index)
	{
		var coin = layout.CoinAmmo(50).Bounds;
		var ammo = layout.CoinAmmo(54).Bounds;
		var safe = layout.SafeViewport;
		int gap = Math.Max(2, (int)MathF.Round(coin.Width * 6f / 44f));
		// Native artwork uses UI units. Leave enough room for the wrench even when
		// the inventory layout editor has shrunk the coin/ammo region.
		int size = Math.Max(coin.Width, (int)MathF.Ceiling(32 * Main.UIScale));
		int step = Math.Max(size + gap, ammo.Center.X - coin.Center.X);
		int left = Math.Clamp(ammo.Center.X - size / 2 - step, safe.Left, Math.Max(safe.Left, safe.Right - size - 2 * step));
		int top = Math.Min(coin.Top, ammo.Top) - gap - size;
		return new Rectangle(left + index * step, Math.Clamp(top, safe.Top, Math.Max(safe.Top, safe.Bottom - size)), size, size);
	}

	private static Vector2 InventoryPanelPosition(Rectangle safe, Rectangle row, float width, float height, float scale)
	{
		float gap = Math.Max(2, 6 * scale);
		float x = Math.Clamp((float)row.Left, safe.Left, Math.Max(safe.Left, safe.Right - width));
		float y = Math.Clamp((float)row.Top, safe.Top, Math.Max(safe.Top, safe.Bottom - height));
		if (row.Right + gap + width <= safe.Right) return new Vector2(row.Right + gap, y);
		if (row.Left - gap - width >= safe.Left) return new Vector2(row.Left - gap - width, y);
		if (row.Bottom + gap + height <= safe.Bottom) return new Vector2(x, row.Bottom + gap);
		if (row.Top - gap - height >= safe.Top) return new Vector2(x, row.Top - gap - height);
		// If the native panel cannot fit on any side, keep the row accessible and expose
		// as much of the native panel as possible (a tall toggler has a fixed-size scroll list).
		return safe.Right - row.Right >= row.Left - safe.Left ? new Vector2(row.Right + gap, y) : new Vector2(row.Left - gap - width, y);
	}
}
