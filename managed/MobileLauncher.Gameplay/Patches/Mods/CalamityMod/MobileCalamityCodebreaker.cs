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
		Asset<Texture2D> Background, Asset<Texture2D> Slot);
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
		computerApi = new(viewedId, center, scale, inDialog, awaitingText, count, bloody, countdown, sync, background, slot);
	}

	private static bool TryGetCodebreakerSlot(Vector2 pointer, out TileEntity entity)
	{
		entity = null;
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
		return Utils.CenteredRectangle(center, api.Slot.Value.Size() * scale).Contains(pointer.ToPoint());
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
