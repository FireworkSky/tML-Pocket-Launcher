using System.Linq;
using Terraria.GameInput;

namespace MobileJoystick;

internal static class ImproveGameKeybinds
{
    // Slot order matches the four directions in the radial editor.
    private static readonly string[] improveGameRadial = {
        "ImproveGame/MasterControl", "ImproveGame/HugeInventory",
        "ImproveGame/BuffTracker", "ImproveGame/QuickShimmerGUI"
    };

    internal static bool CanApplyImproveGameRadial(MobileCustomControl control) =>
        control.Kind == MobileCustomControlKind.RadialMenu &&
        control.RadialActions.All(action => action == MobileControlAction.Unbound) &&
        improveGameRadial.All(PlayerInput.Triggers.Current.KeyStatus.ContainsKey);

    internal static void ApplyImproveGameRadial(MobileCustomControl control)
    {
        control.RadialActions = Enumerable.Repeat(MobileControlAction.ModKeybind, improveGameRadial.Length).ToList();
        control.RadialModKeybinds = improveGameRadial.ToList();
    }

    internal static void OnTouchPress(string binding)
    {
        if (binding == "ImproveGame/MasterControl") MobileExternalUiSystem.PinTouchMasterControl();
    }
}
