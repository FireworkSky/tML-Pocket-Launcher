using System;
using System.Reflection;
using Microsoft.Xna.Framework;
using MonoMod.RuntimeDetour;
using Terraria;
using Terraria.GameInput;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
    private Hook statsUpdateHook;
    private PropertyInfo statsRoot, statsButton, statsWindow;
    private FieldInfo statsDragging;
    private readonly StatsAnchor buttonAnchor = new(), windowAnchor = new();

    private sealed class StatsAnchor
    {
        private UIElement current;
        private StyleDimension left, top;
        private float horizontal, vertical;
        public void Restore() {
            if (current == null) return;
            current.Left = left; current.Top = top;
            current.HAlign = horizontal; current.VAlign = vertical;
            if (current.Parent != null) current.Recalculate();
            current = null;
        }
        public void Set(UIElement element, Vector2 screen, float scale) {
            if (element?.Parent == null) { Restore(); return; }
            if (current != element) {
                Restore(); current = element; left = element.Left; top = element.Top;
                horizontal = element.HAlign; vertical = element.VAlign;
            }
            var pos = screen / scale - element.Parent.GetInnerDimensions().Position();
            if (element.HAlign == 0 && element.VAlign == 0 && element.Left.Percent == 0 && element.Top.Percent == 0 && element.Left.Pixels == pos.X && element.Top.Pixels == pos.Y) return;
            element.HAlign = element.VAlign = 0;
            element.Left.Set(pos.X, 0); element.Top.Set(pos.Y, 0); element.Recalculate();
        }
    }

    private void LoadStatsLayout() {
        if (Main.dedServ || !ModLoader.TryGetMod("ImproveGame", out var mod)) return;
        var type = mod.Code.GetType("ImproveGame.UI.PlayerStats.PlayerStatsGUI");
        statsRoot = type?.GetProperty("Instance"); statsButton = type?.GetProperty("ControllerSwitch"); statsWindow = type?.GetProperty("Window");
        statsDragging = mod.Code.GetType("ImproveGame.UI.PlayerStats.StatsToggle")?.GetField("Dragging", BindingFlags.NonPublic | BindingFlags.Instance);
        var update = mod.Code.GetType("ImproveGame.UIFramework.EventTriggerManager")?.GetMethod("UpdateUI", new[]{typeof(GameTime)});
        if (statsRoot == null || statsButton == null || statsWindow == null || update?.IsStatic != true) return;
        statsUpdateHook = new Hook(update, (Action<Action<GameTime>,GameTime>)((orig,time) => { PlaceStatsUI(); orig(time); PlaceStatsUI(); }));
    }
    private void UnloadStatsLayout() {
        statsUpdateHook?.Dispose(); statsUpdateHook = null; windowAnchor.Restore(); buttonAnchor.Restore();
    }
    private void PlaceStatsUI() {
        if (!Active) { windowAnchor.Restore(); buttonAnchor.Restore(); return; }
        if (statsRoot.GetValue(null) is not UIElement root || statsButton.GetValue(root) is not UIElement button || button.Parent != root) return;
        var inventory = new MobileInventoryLayout(PlayerInput.RealScreenWidth, PlayerInput.RealScreenHeight);
        var ammo = inventory.CoinAmmo(57).Bounds; var safe = inventory.SafeViewport;
        float scale = Math.Max(.01f, Main.UIScale);
        float width = button.Width.Pixels * scale, height = button.Height.Pixels * scale;
        float x = Math.Clamp(ammo.Center.X - width / 2, safe.Left, Math.Max(safe.Left, safe.Right - width));
        float y = Math.Clamp(ammo.Bottom + Math.Max(2, ammo.Height / 7), safe.Top, Math.Max(safe.Top, safe.Bottom - height));
        buttonAnchor.Set(button, new Vector2(x,y), scale);
        if (statsDragging?.GetValue(button) is true) statsDragging.SetValue(button, false);
        if (statsWindow.GetValue(root) is UIElement window && window.Parent == root) {
            var buttonBounds = new Rectangle((int)x,(int)y,Math.Max(1,(int)Math.Ceiling(width)),Math.Max(1,(int)Math.Ceiling(height)));
            var avoid = Rectangle.Union(buttonBounds,CoinAmmoUtilitySlot(inventory,1));
            windowAnchor.Set(window,InventoryPanelPosition(safe,avoid,window.Width.Pixels*scale,window.Height.Pixels*scale,scale),scale);
        } else windowAnchor.Restore();
    }
}
