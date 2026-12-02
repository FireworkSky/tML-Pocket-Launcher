using System;
using System.Runtime.InteropServices;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using ReLogic.Graphics;
using Terraria;
using Terraria.GameContent;
using Terraria.GameInput;

namespace MobileJoystick;

internal static class MobilePerformanceHud
{
	[DllImport("main", EntryPoint = "tml_pocket_bridge_recent_process_pss_kib")]
	private static extern int RecentProcessPssKiB();

	private static int mode;
	private static long nextRefresh;
	private static string[] lines = Array.Empty<string>();
	private static float cachedLineWidth;
	private static DynamicSpriteFont cachedLineFont;
	internal static readonly PerformanceHudDrag Drag = new();
	private static ulong lastDraw;
	private static bool hasBounds;
	private static Rectangle measuredDefault;
	private static Point measuredViewport;
	private static bool ShowInWorld => Visible && !Main.gameMenu && Main.hasFocus
		&& (!Main.ingameOptionsWindow || MobileMenuSystem.DrawingEditorHud) && !Main.inFancyUI && !Main.playerInventory && !Main.mapFullscreen
		&& !Main.drawingPlayerChat && !MobileChatSystem.IsOpen && !Main.editSign && !Main.editChest
		&& Main.LocalPlayer.talkNPC < 0 && MobileJoystickConfig.Instance?.EnableMobileControls == true;
	internal static bool CanGrab => hasBounds && ShowInWorld && Main.GameUpdateCount - lastDraw <= 2;

	internal static Rectangle DefaultBounds(int width, int height)
	{
		if (hasBounds && measuredViewport == new Point(width, height)) return measuredDefault;
		float scale = Math.Min(width / 1280f, height / 576f);
		int panelWidth = Math.Max(1, (int)MathF.Round(230 * scale));
		return new Rectangle((width - panelWidth) / 2, (int)MathF.Round(8 * scale),
			panelWidth, Math.Max(1, (int)MathF.Round(36 * scale)));
	}

	internal static void ClearBounds()
	{
		hasBounds = false;
		Drag.End();
	}

	internal static bool Visible => mode > 0;

	internal static void Cycle()
	{
		mode = (mode + 1) % 4;
		ClearBounds();
		nextRefresh = 0;
	}

	internal static void Draw(SpriteBatch batch)
	{
		if (!ShowInWorld || !FontAssets.MouseText.IsLoaded) {
			ClearBounds();
			return;
		}
		long now = Environment.TickCount64;
		var font = FontAssets.MouseText.Value;
		bool refreshed = false;
		if (now >= nextRefresh) {
			Refresh();
			nextRefresh = now + 250;
			refreshed = true;
		}
		if (refreshed || !ReferenceEquals(cachedLineFont, font)) {
			float measured = 0f;
			foreach (string line in lines) measured = Math.Max(measured, font.MeasureString(line).X);
			cachedLineWidth = measured;
			cachedLineFont = font;
		}

		int screenWidth = PlayerInput.RealScreenWidth, screenHeight = PlayerInput.RealScreenHeight;
		var safe = new MobileInventoryLayout(screenWidth, screenHeight).SafeViewport;
		float scale = MathHelper.Clamp(screenHeight / 720f, .75f, 1.5f);
		float width = cachedLineWidth;
		int basePadding = (int)(10 * scale);
		int baseWidth = (int)Math.Ceiling(width * scale) + basePadding * 2;
		int baseHeight = (int)(font.LineSpacing * scale) * lines.Length + basePadding * 2;
		measuredDefault = new Rectangle((screenWidth - baseWidth) / 2, basePadding, baseWidth, baseHeight);
		measuredViewport = new Point(screenWidth, screenHeight);
		var entry = (MobileMenuSystem.InterfaceLayoutDraft ?? MobileJoystickConfig.Instance?.InterfaceLayout)?.Get(MobileInterfaceRegion.PerformanceHud);
		bool edited = entry != null && float.IsFinite(entry.CenterX) && float.IsFinite(entry.CenterY);
		// Fit the actual translated lines for this mode, including padding.
		scale *= edited ? entry.Scale : 1f;
		scale = Math.Min(scale, Math.Min(safe.Width / (width + 20f), safe.Height / (font.LineSpacing * lines.Length + 20f)));
		int padding = (int)(10 * scale);
		int lineHeight = (int)(font.LineSpacing * scale);
		int panelWidth = (int)Math.Ceiling(width * scale) + padding * 2;
		int panelHeight = lineHeight * lines.Length + padding * 2;
		int x = edited ? (int)MathF.Round(entry.CenterX * screenWidth - panelWidth / 2f) : (screenWidth - panelWidth) / 2;
		int y = edited ? (int)MathF.Round(entry.CenterY * screenHeight - panelHeight / 2f) : padding;
		Rectangle bounds = Drag.Place(new Rectangle(x, y, panelWidth, panelHeight), screenWidth, screenHeight, safe,
			edited ? new Vector3(entry.CenterX, entry.CenterY, entry.Scale) : null);
		if (!edited) measuredDefault = bounds;
		MobileMenuSystem.RecordHudRegion(MobileInterfaceRegion.PerformanceHud, bounds);
		lastDraw = Main.GameUpdateCount;
		hasBounds = true;
		Texture2D pixel = TextureAssets.MagicPixel.Value;
		if (!MobileInterfaceSkin.DrawPanel(batch, bounds, Color.White)) {
			batch.Draw(pixel, bounds, new Color(17, 24, 44) * .9f);
			batch.Draw(pixel, new Rectangle(bounds.X, bounds.Y, bounds.Width, Math.Max(1, padding / 5)), new Color(109, 188, 200));
		}
		Vector2 position = new(bounds.X + padding, bounds.Y + padding);
		Vector2 shadowOffset = new(1.5f * scale, 1.5f * scale);
		Color shadowColor = new(0, 0, 0, 200);
		foreach (string line in lines) {
			batch.DrawString(font, line, position + shadowOffset, shadowColor, 0f, Vector2.Zero, scale, SpriteEffects.None, 0f);
			batch.DrawString(font, line, position, Color.White, 0f, Vector2.Zero, scale, SpriteEffects.None, 0f);
			position.Y += lineHeight;
		}
	}

	private static void Refresh()
	{
		var read = AppContext.GetData("MobileLauncher.FrameStatistics")
			as Func<(double Fps, double MeanMs, double LowFps, double P95Ms, double WorstMs)>;
		var sample = read?.Invoke() ?? default;
		string fps = sample.Fps > 0 ? $"{sample.Fps:F0}" : "—";
		string T(string key) => MobileSettingsCatalog.Text(key);
		string FrameTime(double milliseconds) => sample.Fps > 0 ? $"{milliseconds:F1} ms" : "—";
		int pssKiB = RecentProcessPssKiB();
		string ram = pssKiB > 0 ? $"{(pssKiB + 512L) / 1024} MiB" : "—";
		string summary = $"{fps} FPS    RAM {ram}";
		if (mode == 1) {
			lines = new[] { summary };
			return;
		}
		string timing = $"{T("PerformanceMean")} {FrameTime(sample.MeanMs)}    1% Low {(sample.LowFps > 0 ? sample.LowFps.ToString("F0") + " FPS" : "—")}";
		if (mode == 2) {
			lines = new[] { summary, timing };
			return;
		}
		double heapMiB = GC.GetGCMemoryInfo().TotalCommittedBytes / (1024d * 1024d);
		lines = new[] {
			summary,
			timing,
			$"P95 {FrameTime(sample.P95Ms)}    {T("PerformanceWorst")} {FrameTime(sample.WorstMs)}",
			$"{T("PerformanceResolution")} {PlayerInput.RealScreenWidth} × {PlayerInput.RealScreenHeight}",
			$"{T("PerformanceManagedMemory")} {heapMiB:F0} MiB",
		};
	}
}
