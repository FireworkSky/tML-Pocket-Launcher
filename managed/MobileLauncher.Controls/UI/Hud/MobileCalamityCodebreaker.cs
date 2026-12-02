using System;
using System.Reflection;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Graphics;
using MonoMod.RuntimeDetour;
using ReLogic.Content;
using Terraria;
using Terraria.Audio;
using Terraria.DataStructures;
using Terraria.ID;
using Terraria.ModLoader;

namespace MobileJoystick;

public sealed partial class MobileCalamityUiSystem
{
	private sealed record CodebreakerApi(PropertyInfo ViewedId, PropertyInfo Center, PropertyInfo Scale, PropertyInfo InDialog,
		FieldInfo Count, FieldInfo Bloody, FieldInfo Countdown, MethodInfo SchematicClick, MethodInfo CellClick, int VeinType,
		Asset<Texture2D> Background, Asset<Texture2D> Slot, Asset<Texture2D> Schematic);
	private static CodebreakerApi computerApi;
	private static bool consumedComputerClick;

	private void RegisterCodebreaker(Mod calamity)
	{
		Type ui = calamity.Code.GetType("CalamityMod.UI.DraedonSummoning.CodebreakerUI");
		Type entity = calamity.Code.GetType("CalamityMod.TileEntities.TECodebreaker");
		if (ui == null || entity == null) return;
		var draw = ui.GetMethod("Draw", Flags, null, new[] { typeof(SpriteBatch) }, null);
		var viewedId = ui.GetProperty("ViewedTileEntityID", Flags);
		var center = ui.GetProperty("BackgroundCenter", Flags);
		var scale = ui.GetProperty("GeneralScale", Flags);
		var inDialog = ui.GetProperty("DisplayingCommunicationText", Flags);
		var count = entity.GetField("InputtedCellCount", Flags);
		var bloody = entity.GetField("ContainsBloodyVein", Flags);
		var countdown = entity.GetField("DecryptionCountdown", Flags);
		var schematicClick = ui.GetMethod("HandleSchematicSlotInteractions", Flags, null, [entity, typeof(Vector2), typeof(Vector2)], null);
		var cellClick = ui.GetMethod("HandleCellSlotInteractions", Flags, null, [entity, typeof(Item), typeof(Vector2), typeof(Vector2)], null);
		if (draw?.IsStatic != true || draw.ReturnType != typeof(void) || viewedId?.PropertyType != typeof(int)
			|| center?.PropertyType != typeof(Vector2) || scale?.PropertyType != typeof(float)
			|| inDialog?.PropertyType != typeof(bool)
			|| count?.FieldType != typeof(int) || bloody?.FieldType != typeof(bool) || countdown?.FieldType != typeof(int)
			|| schematicClick?.IsStatic != true || cellClick?.IsStatic != true) return;
		if (!ModContent.RequestIfExists<Texture2D>("CalamityMod/UI/DraedonSummoning/DraedonDecrypterBackground", out var background)
			|| !ModContent.RequestIfExists<Texture2D>("CalamityMod/UI/DraedonsArsenal/PowerCellSlot_Empty", out var slot)
			|| !ModContent.RequestIfExists<Texture2D>("CalamityMod/UI/DraedonSummoning/EncryptedSchematicSlotBackground", out var schematic)
			|| !calamity.TryFind<ModItem>("BloodyVein", out var vein)) return;
		hooks.Add(new Hook(draw, (Action<Action<SpriteBatch>, SpriteBatch>)DrawCodebreaker));
		computerApi = new(viewedId, center, scale, inDialog, count, bloody, countdown, schematicClick, cellClick, vein.Type, background, slot, schematic);
	}

	private static bool TryGetCodebreakerSlot(Vector2 pointer, out TileEntity entity, out bool schematic)
	{
		entity = null;
		schematic = false;
		var api = computerApi;
		if (api == null || !MobileInventorySystem.Active || !Main.hasFocus || Main.LocalPlayer.channel || Main.LocalPlayer.dead) return false;
		int id = (int)api.ViewedId.GetValue(null);
		if (id < 0 || !TileEntity.ByID.TryGetValue(id, out entity) || !api.Count.DeclaringType.IsInstanceOfType(entity)
			|| (bool)api.InDialog.GetValue(null)) return false;
		Vector2 worldCenter = new(entity.Position.X * 16 + 40, entity.Position.Y * 16 + 64);
		if (Vector2.DistanceSquared(Main.LocalPlayer.Center, worldCenter) > 270f * 270f) return false;
		// CodebreakerUI draws on a None-scale layer and includes UIScale in GeneralScale.
		float scale = (float)api.Scale.GetValue(null);
		Vector2 center = (Vector2)api.Center.GetValue(null) + (new Vector2(60f) - api.Background.Value.Size() * .5f) * scale;
        schematic = Utils.CenteredRectangle(center + Vector2.UnitY * 70f * scale, api.Schematic.Value.Size() * scale).Contains(pointer.ToPoint());
        return schematic || Utils.CenteredRectangle(center, api.Slot.Value.Size() * scale).Contains(pointer.ToPoint());
    }

    private static bool DropComputerItem(TileEntity entity, bool schematic, Item source, int amount, bool sourceAllowed)
    {
        consumedComputerClick = true;
        var api = computerApi;
        if (!sourceAllowed || source == null || (int)api.Countdown.GetValue(entity) > 0) return true;
        Item cursor = Main.mouseItem;
        bool fromBag = !ReferenceEquals(cursor, source);
        var bag = Main.LocalPlayer.inventory;
        int index = fromBag ? Array.IndexOf(bag, source) : -1;
        if (fromBag && (index < 0 || !cursor.IsAir || source.IsAir)) return true;
        // Schematic exchange consumes the cursor item as one unit. Protect stacked copies.
        if (schematic && source.stack > 1) return true;
        bool split = fromBag && amount > 0 && amount < source.stack;
        bool left = Main.mouseLeft, release = Main.mouseLeftRelease;
        if (fromBag) Main.mouseItem = split ? ItemLoader.TransferWithLimit(source, amount) : source;
        try {
            Main.mouseLeft = Main.mouseLeftRelease = true;
            // The real touch was hit-tested above. Supply the current mouse center only to
            // the selected handler; never move the global pointer over other UI buttons.
            Vector2 center = Main.MouseScreen;
            Vector2 area = new Vector2(2f);
            if (schematic) api.SchematicClick.Invoke(null, [entity, center, area]);
            else {
                int type = (bool)api.Bloody.GetValue(entity) ? api.VeinType : powerCellType;
                var stored = new Item(type) { stack = (int)api.Count.GetValue(entity) };
                api.CellClick.Invoke(null, [entity, stored, center, area]);
            }
        } finally {
            Main.mouseLeft = left;
            Main.mouseLeftRelease = release;
            if (fromBag) {
                if (split) source.stack += Main.mouseItem.IsAir ? 0 : Main.mouseItem.stack;
                else bag[index] = Main.mouseItem;
                Main.mouseItem = cursor;
            }
        }
        Recipe.FindRecipes();
        return true;
    }

	private static void DrawCodebreaker(Action<SpriteBatch> orig, SpriteBatch batch)
	{
		bool consumed = consumedComputerClick;
		consumedComputerClick = false;
		if (!consumed && !MobileInventorySystem.HasItemGesture) { orig(batch); return; }
		bool left = Main.mouseLeft;
		try { Main.mouseLeft = false; orig(batch); }
		finally { Main.mouseLeft = left; }
	}
}
