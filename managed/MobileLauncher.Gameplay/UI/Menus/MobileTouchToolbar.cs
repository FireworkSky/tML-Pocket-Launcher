using System;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Terraria;

namespace MobileJoystick;

public partial class MobileMenuSystem
{
    private const float MinToolbarScale = .65f, MaxToolbarScale = 1.5f;
    private float toolbarPixels, toolbarSlideStart, toolbarSlideWidth;
    private bool toolbarMoving, toolbarSizing, toolbarOwnsPointer;
    private Vector2 toolbarGrab;

    private void LayoutTouchToolbar(int width, int height, bool editing, bool blocked)
    {
        var config = MobileJoystickConfig.Instance;
        float factor = Math.Clamp(config.EditorToolbarScale, MinToolbarScale, MaxToolbarScale);
        if (!float.IsFinite(factor)) factor = 1f;
        float baseScale = Math.Min(layout.Scale, Math.Min(width / (740f * MaxToolbarScale), height / (310f * MaxToolbarScale)));
        // On small screens use all available space at the top of the slider's range.
        toolbarPixels = editing ? Math.Max(.01f, baseScale * factor) : layout.Scale;
        float s = toolbarPixels;
        float x = (width - 536 * s) * .5f, y = 14 * s;
        if (editing) {
            if (config.EditorToolbarX is float nx && float.IsFinite(nx)) x = nx * width;
            if (config.EditorToolbarY is float ny && float.IsFinite(ny)) y = ny * height;
            x = Math.Clamp(x, 120 * s, Math.Max(120 * s, width - 616 * s));
            y = Math.Clamp(y, 0, Math.Max(0, height - 288 * s));
        }
        touchEditorPanel = new Rectangle((int)x, (int)y, (int)(536 * s), (int)((editing ? 176 : 200) * s));
        toolbarOwnsPointer = false;
        if (!editing || blocked) { toolbarMoving = toolbarSizing = false; return; }
        var grip = EditorScreenAt(10, 124, 154, 42);
        var track = EditorScreenAt(310, 124, 206, 42);
        if (pressed && !editorDragging && !editorSizing) {
            toolbarMoving = grip.Contains(pressPosition.ToPoint());
            toolbarSizing = track.Contains(pressPosition.ToPoint());
            if (toolbarMoving) toolbarGrab = pressPosition - new Vector2(x,y);
            if (toolbarSizing) { toolbarSlideStart = track.X; toolbarSlideWidth = Math.Max(1,track.Width); }
        }
        toolbarOwnsPointer = toolbarMoving || toolbarSizing;
        if (toolbarOwnsPointer && (down || released)) {
            consumed = true;
            if (toolbarMoving) {
                Vector2 target = pointer - toolbarGrab;
                config.EditorToolbarX = Math.Clamp(target.X, 120*s, Math.Max(120*s,width-616*s)) / width;
                config.EditorToolbarY = Math.Clamp(target.Y, 0, Math.Max(0,height-288*s)) / height;
            } else {
                config.EditorToolbarScale = MathHelper.Lerp(MinToolbarScale, MaxToolbarScale,
                    Math.Clamp((pointer.X - toolbarSlideStart) / toolbarSlideWidth, 0f, 1f));
            }
            modDirty = true;
        }
        if (!down || released) toolbarMoving = toolbarSizing = false;
    }

    private void DrawToolbarAdjustment(SpriteBatch batch)
    {
        var grip = EditorAt(10, 124, 154, 42);
        DrawEditorSurface(batch, grip, toolbarMoving);
        Label(batch, T("MoveEditorBar"), grip, .68f, true);
        Label(batch, T("EditorBarSize"), EditorAt(170,124,135,42), .68f, true);
        var rail = EditorAt(310,138,206,14);
        float amount = Math.Clamp((MobileJoystickConfig.Instance.EditorToolbarScale - MinToolbarScale) / (MaxToolbarScale - MinToolbarScale),0f,1f);
        MobileMenuFrame.Draw(batch, Texture("EditorSliderTrack"), rail, Color.White, toolbarPixels, 6);
        int w = Math.Max(2,(int)(25 * toolbarPixels)), h = Math.Max(2,(int)(32 * toolbarPixels));
        batch.Draw(Texture("PlayerSliderKnob"), new Rectangle(rail.X + (int)(amount * rail.Width) - w/2, rail.Center.Y - h/2, w, h), Color.White);
    }
}
