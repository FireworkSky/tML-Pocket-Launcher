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
		PropertyInfo AwaitingText, FieldInfo Count, FieldInfo Bloody, FieldInfo Countdown, MethodInfo Sync,
		Asset<Texture2D> Background, Asset<Texture2D> Slot, FieldInfo HeldSchematic, MethodInfo InteractSchematic,
		Asset<Texture2D> SchematicSlot);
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
		var awaitingText = ui.GetProperty("AwaitingDecryptionTextClose", Flags);
		var count = entity.GetField("InputtedCellCount", Flags);
		var bloody = entity.GetField("ContainsBloodyVein", Flags);
		var countdown = entity.GetField("DecryptionCountdown", Flags);
		var sync = entity.GetMethod("SyncContainedStuff", Flags, null, Type.EmptyTypes, null);
		if (draw?.IsStatic != true || draw.ReturnType != typeof(void) || viewedId?.PropertyType != typeof(int)
			|| center?.PropertyType != typeof(Vector2) || scale?.PropertyType != typeof(float)
			|| inDialog?.PropertyType != typeof(bool) || awaitingText?.SetMethod == null || awaitingText.PropertyType != typeof(bool)
			|| count?.FieldType != typeof(int) || bloody?.FieldType != typeof(bool) || countdown?.FieldType != typeof(int)
			|| sync?.ReturnType != typeof(void)) return;
		if (!ModContent.RequestIfExists<Texture2D>("CalamityMod/UI/DraedonSummoning/DraedonDecrypterBackground", out var background)
			|| !ModContent.RequestIfExists<Texture2D>("CalamityMod/UI/DraedonsArsenal/PowerCellSlot_Empty", out var slot)) return;
		hooks.Add(new Hook(draw, (Action<Action<SpriteBatch>, SpriteBatch>)DrawCodebreaker));
		var heldSchematic = entity.GetField("HeldSchematicID", Flags);
		var interact = ui.GetMethod("HandleSchematicSlotInteractions", Flags, null, new[] { entity, typeof(Vector2), typeof(Vector2) }, null);
		ModContent.RequestIfExists<Texture2D>("CalamityMod/UI/DraedonSummoning/EncryptedSchematicSlotBackground", out var schematicSlot);
		computerApi = new(viewedId, center, scale, inDialog, awaitingText, count, bloody, countdown, sync, background, slot,
			heldSchematic, interact, schematicSlot);
	}

	private static bool TryGetCodebreakerSlot(Vector2 pointer, out TileEntity entity, out Rectangle schematic)
	{
		entity = null;
		schematic = default;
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
		if (Utils.CenteredRectangle(center, api.Slot.Value.Size() * scale).Contains(pointer.ToPoint())) return true;
		center.Y += 70f * scale;
		if (api.InteractSchematic?.IsStatic != true || api.HeldSchematic?.FieldType != typeof(int) || api.SchematicSlot == null) return false;
		schematic = Utils.CenteredRectangle(center, api.SchematicSlot.Value.Size() * scale);
		return schematic.Contains(pointer.ToPoint());
	}

	private static bool UseCodebreakerSchematic(TileEntity entity, Rectangle bounds, Vector2 pointer, Item source, bool sourceAllowed)
	{
		consumedComputerClick = true;
		Item cursor = Main.mouseItem;
		if (!sourceAllowed || source == null || !cursor.IsAir && !ReferenceEquals(source, cursor)) return true;
		// Calamity expects a single schematic on the cursor. Other mods can raise its stack limit.
		bool stacked = source.stack > 1;
		int held = (int)computerApi.HeldSchematic.GetValue(entity);
		if (stacked && held != 0) return true;
		Item offered = stacked ? source.Clone() : source;
		if (stacked) offered.stack = 1;
		bool left = Main.mouseLeft, release = Main.mouseLeftRelease;
		int mouseX = Main.mouseX, mouseY = Main.mouseY;
		try {
			Main.mouseItem = offered;
			Main.mouseLeft = Main.mouseLeftRelease = true;
			Main.mouseX = (int)pointer.X;
			Main.mouseY = (int)pointer.Y;
			computerApi.InteractSchematic.Invoke(null, new object[] { entity, bounds.Center.ToVector2(), bounds.Size() });
			if (stacked && offered.IsAir) source.stack--;
		}
		finally {
			Main.mouseItem = cursor;
			Main.mouseLeft = left;
			Main.mouseLeftRelease = release;
			Main.mouseX = mouseX;
			Main.mouseY = mouseY;
		}
		if ((int)computerApi.HeldSchematic.GetValue(entity) != held) Recipe.FindRecipes();
		return true;
	}

	private static bool DropCodebreakerCells(TileEntity entity, Item source, int amount, bool sourceAllowed)
	{
		// Leave other cursor items (e.g. a Bloody Vein in a secret seed) to the mod's own click handler.
		if (source != null && !source.IsAir && ReferenceEquals(source, Main.mouseItem) && source.type != powerCellType) return false;
		consumedComputerClick = true;
		var api = computerApi;
		if (!sourceAllowed || source == null || source.IsAir || source.type != powerCellType
			|| (!Main.mouseItem.IsAir && !ReferenceEquals(source, Main.mouseItem)) || (int)api.Countdown.GetValue(entity) > 0) return true;
		int stored = (int)api.Count.GetValue(entity);
		if (stored < 0 || stored >= 9999 || stored > 0 && (bool)api.Bloody.GetValue(entity)) return true;
		int count = Math.Min(9999 - stored, amount > 0 ? Math.Min(amount, source.stack) : source.stack);
		if (count <= 0) return true;
		api.Bloody.SetValue(entity, false);
		api.Count.SetValue(entity, stored + count);
		source.stack -= count;
		if (source.stack == 0) source.TurnToAir();
		api.AwaitingText.SetValue(null, false);
		api.Sync.Invoke(entity, null);
		SoundEngine.PlaySound(SoundID.Grab);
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
