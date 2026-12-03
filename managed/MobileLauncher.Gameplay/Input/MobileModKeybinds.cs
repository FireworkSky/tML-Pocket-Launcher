using System;
using System.Collections.Generic;
using System.Linq;
using Terraria;
using Terraria.GameInput;
using Terraria.Localization;

namespace MobileJoystick;

internal static class MobileModKeybinds
{
    private static readonly HashSet<string> current = new(StringComparer.Ordinal);
    private static readonly HashSet<string> previous = new(StringComparer.Ordinal);

    internal static string[] Registered => PlayerInput.Triggers.Current.KeyStatus.Keys
        .Where(key => key.Contains('/')).OrderBy(key => key, StringComparer.Ordinal).ToArray();

    internal static string Label(string key)
    {
        if (string.IsNullOrEmpty(key)) return MobileSettingsCatalog.Text("ModKeybind");
        string[] parts = key.Split('/', 2);
        if (parts.Length != 2) return key;
        string localization = $"Mods.{parts[0]}.Keybinds.{parts[1]}.DisplayName";
        string name = Language.Exists(localization) ? Language.GetTextValue(localization) : parts[1];
        return parts[0] + ": " + name;
    }

    internal static void BeginFrame() { previous.Clear(); previous.UnionWith(current); current.Clear(); }
    internal static void Hold(string key)
    {
        if (!string.IsNullOrEmpty(key) && PlayerInput.Triggers.Current.KeyStatus.ContainsKey(key)) current.Add(key);
    }

    internal static bool IsHeld(string key) => !string.IsNullOrEmpty(key) && current.Contains(key);

    // Runs before Player.Update/ProcessTriggers, with native keyboard input intact.
    internal static void Apply()
    {
        if (current.Count == 0 && previous.Count == 0) return;
        var triggers = PlayerInput.Triggers;
        foreach (string key in current) ApplyKey(triggers, key, heldNow: true);
        foreach (string key in previous)
            if (!current.Contains(key)) ApplyKey(triggers, key, heldNow: false);
    }

    private static void ApplyKey(TriggersPack triggers, string key, bool heldNow)
    {
        if (!triggers.Current.KeyStatus.TryGetValue(key, out bool physical)) return;
        bool down = physical || heldNow;
        bool old = triggers.Old.KeyStatus.TryGetValue(key, out bool value) && value;
        if (heldNow && !previous.Contains(key))
            ImproveGameKeybinds.OnTouchPress(key);
        triggers.Current.KeyStatus[key] = down;
        triggers.JustPressed.KeyStatus[key] = down && !old;
        triggers.JustReleased.KeyStatus[key] = !down && old;
    }

    internal static void Reset() { current.Clear(); previous.Clear(); }
}
