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
		return anchor.InUse && !(anchor.GetTileEntity() is ModTileEntity entity && entity.Mod.Name == "MagicStorage");
	}
}
