using System;
using System.Runtime.InteropServices;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using Newtonsoft.Json;
using Terraria.GameInput;

namespace MobileJoystick;

public partial class MobileMenuSystem
{
    private MobileCustomControl namingControl;
    private int nameSession;
    private readonly ushort[] nameUnits = new ushort[64];
    private string initialName;

    [DllImport("main", EntryPoint = "tml_pocket_name_open")]
    private static extern int OpenName([MarshalAs(UnmanagedType.LPUTF8Str)] string options, int id);
    [DllImport("main", EntryPoint = "tml_pocket_name_read")]
    private static extern int ReadName(int id, [Out] ushort[] units, out int length);
    [DllImport("main", EntryPoint = "tml_pocket_name_close")]
    private static extern void CloseName(int id);

    private static string ModNameKey(MobileCustomControl control) => control.Kind == MobileCustomControlKind.Button
        ? MobileModKeybinds.ButtonKey(control.Action, control.ModKeybind, control.Launcher) : null;

    private void DrawModNameRow(SpriteBatch batch, MobileCustomControl control, string key, Rectangle panel)
    {
        var row = PropertyAt(panel, 10, 58, 420, 42);
        var field = PropertyAt(panel, 134, 58, 278, 42);
        DrawPropertyRow(batch, panel, 58, 42, T("ModButtonName"));
        string fallback = MobileModKeybinds.FunctionName(key);
        Label(batch, string.IsNullOrWhiteSpace(control.Name) ? fallback : control.Name, field, .68f, right: true);
        if (!Hit(row) || namingControl == control) return;
        FinishModName(true);
        float width = Math.Max(1, PlayerInput.RealScreenWidth), height = Math.Max(1, PlayerInput.RealScreenHeight);
        var options = new { value = control.Name ?? "", hint = fallback, x = field.Left / width, y = field.Top / height,
            right = field.Right / width, bottom = field.Bottom / height };
        // ASCII JSON also carries supplementary characters through JNI's modified UTF-8 interface.
        string json = JsonConvert.SerializeObject(options, new JsonSerializerSettings { StringEscapeHandling = StringEscapeHandling.EscapeNonAscii });
        if (OpenName(json, ++nameSession) != 0) return;
        initialName = control.Name;
        namingControl = control;
    }

    private void PollModName()
    {
        if (namingControl == null) return;
        int state = ReadName(nameSession, nameUnits, out int length);
        if (state == 0) return;
        var text = System.Text.Encoding.Unicode.GetString(MemoryMarshal.AsBytes(nameUnits.AsSpan(0, length)));
        namingControl.Name = string.IsNullOrWhiteSpace(text) ? null : text.Trim();
        if (state == 2) FinishModName(true);
    }

    private void FinishModName(bool commit)
    {
        if (namingControl == null) return;
        if (!commit) namingControl.Name = initialName;
        else if (namingControl.Name != initialName) RecordCustomEdit();
        namingControl = null;
        CloseName(nameSession);
    }
}
