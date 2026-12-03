using Microsoft.Xna.Framework;
using Terraria;
using Terraria.UI;

namespace MobileJoystick;

public partial class MobileInventorySystem
{
	private bool TryTransferToFisher(Vector2 dropPosition)
	{
		var held = dragSource.Value;
		if (MobileExternalUiSystem.FisherOpen && !held.Locked && held.Context == ItemSlot.Context.InventoryItem
			&& ReferenceEquals(held.Items, Main.LocalPlayer.inventory) && dragAmount == 0 && Main.mouseItem.IsAir
			&& Main.LocalPlayer.ItemTimeIsZero && Main.LocalPlayer.itemAnimation == 0) {
			var destination = dragging ? MobileExternalUiSystem.FisherSlotAt(dropPosition) : null;
			if (destination != null || !dragging && held.Bounds.Contains(dropPosition.ToPoint()) && !MobileExternalUiSystem.BlocksInventory(dropPosition)) {
				TransferToFisher(held, destination, dropPosition);
				dragSource = null;
				dragging = false;
				CloseRecipeDetails();
				return true;
			}
		}
		return false;
	}

	private void TransferToFisher(InventoryGestureSlot source, UIElement destination, Vector2 position)
	{
		int previousOverride = Main.cursorOverride;
		try {
			Main.cursorOverride = 0;
			NativeTouchClick(() => ItemSlot.LeftClick(source.Items, source.Context, source.Index));
			if (destination == null || Main.mouseItem.IsAir) return;
			try {
				// The mod owns slot restrictions, stacking, tile updates and multiplayer sync.
				destination.LeftMouseDown(new UIMouseEvent(destination, position / Main.UIScale));
			} finally {
				if (!Main.mouseItem.IsAir && source.Item.IsAir)
					NativeTouchClick(() => ItemSlot.LeftClick(source.Items, source.Context, source.Index));
			}
		} finally {
			Main.cursorOverride = previousOverride;
		}
	}
}
