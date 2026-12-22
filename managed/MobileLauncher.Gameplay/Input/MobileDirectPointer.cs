using System.Collections.Generic;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.GameInput;

namespace MobileJoystick;

internal static class MobileDirectPointer
{
    private const int NoContact = -1;
    private static Vector2 cursor = new(.5f, .5f);

    // A HUD finger must never become a native mouse press on the panel below it.
    // Keep the mouse parked unless a separate finger is operating the UI.
    private static readonly HashSet<int> pointerControlFingers = new();
    private static bool parkDirectPointer;
    private static int directPointerFinger = NoContact;
    internal static Vector2 WheelPointer => parkDirectPointer && directPointerFinger != NoContact
        ? ScreenPosition : MobileMouseButtons.LastPointer;
    internal static bool WantsTapMouse => Main.hasFocus && (Main.gameMenu || Main.inFancyUI)
        && !MobileMenuSystem.UsesDirectEditorTouch;
    private static Vector2 Bounds => MobileTouchInput.Bounds;
    internal static Vector2 ScreenPosition => cursor * (Bounds - Vector2.One);

    internal static void SetScreenPosition(Vector2 position)
    {
        var screen = Bounds - Vector2.One;
        cursor = Vector2.Clamp(position / Vector2.Max(screen, Vector2.One), Vector2.Zero, Vector2.One);
    }

    internal static bool ReadTouchpad(ref Vector2 position)
    {
        if (MobileJoystickInput.TouchpadActive && MobileJoystickInput.TouchpadPointer is { } pointer)
        {
            position = pointer;
            return MobileJoystickInput.TouchpadLeft;
        }
        position = ScreenPosition;
        return false;
    }

    internal static (Vector2 Position, bool Pressed)? Sample()
    {
        if (InputDeviceHud.HasTargets || InputDeviceHud.CapturedThisSample)
        {
            var remaining = MobileTouchInput.GetState();
            if (InputDeviceHud.CapturedThisSample)
            {
                parkDirectPointer = true;
                if (remaining.Count == 0)
                {
                    MobileTouchInput.SampleTapMouse(WantsTapMouse);
                    SetScreenPosition(MobileMouseButtons.LastPointer);
                    return (ScreenPosition, InputDeviceHud.TouchLeftDown);
                }
            }
        }
        if (StargazingTouch.Sample() is { } telescope)
        {
            MobileTouchInput.SampleTapMouse(false);
            SetScreenPosition(telescope.Position);
            return telescope;
        }
        var directMouse = MobileTouchInput.SampleTapMouse(WantsTapMouse);
        if (Main.hasFocus && !MobileMenuSystem.UsesDirectEditorTouch && !Main.gameMenu && !Main.inFancyUI)
        {
            var directTouches = MobileTouchInput.GetState();
            // Keep the release reserved across repeated polls of the same sample.
            pointerControlFingers.RemoveWhere(id => !ContainsContact(directTouches, id));
            MobileTouchContact? otherTouch = null;
            foreach (var touch in directTouches)
            {
                if (touch.State == TouchPhase.Pressed && MobileJoystickInput.StartsOnDirectControl(touch, pointerControlsOnly: true))
                {
                    pointerControlFingers.Add(touch.Id);
                    parkDirectPointer = true;
                }
                if (pointerControlFingers.Contains(touch.Id)) continue;
                if (touch.Id == directPointerFinger || !otherTouch.HasValue && touch.State == TouchPhase.Pressed
                    && !MobileJoystickInput.StartsOnDirectControl(touch)) otherTouch = touch;
            }
            if (PlayerInput.UsingGamepad) parkDirectPointer = false;
            if (parkDirectPointer && otherTouch is { } other)
            {
                if (InputDeviceHud.CapturedThisSample || pointerControlFingers.Count != 0 || other.Id == directPointerFinger)
                {
                    // Keep the UI finger independent of the wheel finger.
                    directPointerFinger = other.Id;
                    SetScreenPosition(other.Position);
                    return (other.Position, other.State is TouchPhase.Pressed or TouchPhase.Moved);
                }
                parkDirectPointer = false;
            }
            directPointerFinger = otherTouch?.Id ?? NoContact;
            if (parkDirectPointer)
            {
                SetScreenPosition(MobileMouseButtons.LastPointer);
                return (ScreenPosition, false);
            }
        }
        else
        {
            pointerControlFingers.Clear();
            directPointerFinger = NoContact;
            parkDirectPointer = false;
        }
        return directMouse;
    }

    private static bool ContainsContact(List<MobileTouchContact> touches, int id)
    {
        foreach (var touch in touches)
            if (touch.Id == id) return true;
        return false;
    }

    internal static void Reset()
    {
        pointerControlFingers.Clear();
        directPointerFinger = NoContact;
        parkDirectPointer = false;
        cursor = new(.5f, .5f);
    }
}
