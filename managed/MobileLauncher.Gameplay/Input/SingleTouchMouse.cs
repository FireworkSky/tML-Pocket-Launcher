using System.Collections.Generic;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input.Touch;

namespace MobileJoystick;

internal sealed class SingleTouchMouse
{
    private readonly LinkedList<(Vector2 Position, bool Pressed)> edges = new();
    private int? finger;
    private Vector2 latestPosition, pointer;
    private bool pressed;

    internal void Record(int id, TouchLocationState state, Vector2 position, bool reserved)
    {
        if (state == TouchLocationState.Pressed) {
            if (finger.HasValue || reserved) return;
            // Discard a stale backlog after a long stall instead of replaying it into a new UI.
            if (edges.Count >= 64) {
                Reset();
                return;
            }
            finger = id;
            latestPosition = position;
            edges.AddLast((position, true));
        }
        else if (id == finger) {
            latestPosition = position;
            if (state is TouchLocationState.Released or TouchLocationState.Invalid) {
                if (state == TouchLocationState.Released)
                    edges.AddLast((position, false));
                else if (edges.Last is { Value.Pressed: true })
                    edges.RemoveLast();
                else
                    edges.AddLast((new Vector2(-1, -1), false));
                finger = null;
            }
        }
    }

    internal (Vector2 Position, bool Pressed)? Sample()
    {
        // Terraria compares consecutive mouse states. Keep both edges even for a
        // tap that starts and finishes between two PlayerInput updates, then yield
        // once idle so external gamepad navigation is not overwritten.
        if (edges.First is { } edge) {
            (pointer, pressed) = edge.Value;
            edges.RemoveFirst();
            return (pointer, pressed);
        }
        if (finger.HasValue) {
            pointer = latestPosition;
            return (pointer, pressed);
        }
        return pressed ? (pointer, pressed) : null;
    }

    internal void Reset(Vector2 position = default)
    {
        edges.Clear();
        finger = null;
        pointer = position;
        pressed = false;
    }
}
