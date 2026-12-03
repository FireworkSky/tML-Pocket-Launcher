using Terraria;
using Terraria.ModLoader;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	// StorageAccess and portable access anchor a tile entity, but Magic Storage
	// draws its own panel in a layer above the inventory.
	private static bool RequiresNativeTileInventory()
	{
		var anchor = Main.LocalPlayer.tileEntityAnchor;
		if (!anchor.InUse) return false;
		var entity = anchor.GetTileEntity();
		if (entity is ModTileEntity modded && modded.Mod.Name == "MagicStorage") return false;
		return DisplayInventory.Read(entity).Owner == null
			|| !WorldGen.InWorld(entity.Position.X, entity.Position.Y)
			|| !entity.IsTileValidForEntity(entity.Position.X, entity.Position.Y);
	}
}
