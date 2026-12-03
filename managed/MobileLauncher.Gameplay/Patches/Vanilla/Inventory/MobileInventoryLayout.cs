using System;
using Microsoft.Xna.Framework;

namespace MobileJoystick;

internal readonly record struct InventoryElement(string Id, Rectangle Bounds)
{
	public static implicit operator Rectangle(InventoryElement element) => element.Bounds;
	public static implicit operator InventoryElement(Rectangle bounds) => new(null, bounds);
	public bool Contains(Point point) => Bounds.Contains(point);
}

internal readonly struct MobileInventoryLayout
{
	// The inventory is redrawn every frame. Reuse the serialized IDs when resolving its geometry and artwork.
	private static string[] IndexedIds(string prefix, int count, int start = 0)
	{
		var ids = new string[count];
		for (int i = 0; i < ids.Length; i++) ids[i] = prefix + (start + i);
		return ids;
	}

	private static readonly string[] inventoryIds = IndexedIds("Inventory", 50);
	private static readonly string[] coinAmmoIds = IndexedIds("CoinAmmo", 8, 50);
	private static readonly string[] recipeIds = IndexedIds("Recipe", 40);
	private static readonly string[] containerIds = IndexedIds("Container", 40);
	private static readonly string[] shopIds = IndexedIds("ShopSlot", 40);
	private static readonly string[] housingIds = IndexedIds("Housing", 50);
	private static readonly string[][] gearIds = Array.ConvertAll(IndexedIds("Gear", 8), column => IndexedIds(column + "_", 5));
	public readonly float Scale;
	public readonly int Width;
	public readonly int Height;
	public readonly int SideInset;
	public readonly int TopInset;
	private readonly MobileInterfaceLayoutProfile profile;
	private readonly Rectangle viewport;
	public Rectangle SafeViewport => new(SideInset, TopInset, Math.Max(1, Width - 2 * SideInset), Math.Max(1, Height - 2 * TopInset));
	public MobileInventoryLayout(int width, int height, int edgePadding = -1)
		: this(width, height, edgePadding, null)
	{
	}

	public MobileInventoryLayout(int width, int height, int edgePadding, MobileInterfaceLayoutProfile explicitProfile)
	{
		profile = explicitProfile ?? MobileJoystickConfig.Instance?.InterfaceLayout;
		viewport = new Rectangle(0, 0, width, height);
		Width = width;
		Height = height;
		float screenScale = Math.Min(width / 1280f, height / 576f);
		SideInset = (int)MathF.Ceiling(Math.Max(18, edgePadding < 0 ? MobileJoystickConfig.Instance?.EdgePadding ?? 18 : edgePadding) * screenScale);
		TopInset = Math.Max(2, (int)(4 * screenScale));
		// Layout is drawn in physical pixels. A 48-unit slot is 48px at 100% UI scale.
		// Keep room for the bag (670), a gutter (8) and the widest right panel (560).
		float widthLimit = Math.Max(1, width - 2 * SideInset) / (670f + 8f + 560f);
		// Reserve the bottom control band and a gap above its highest action button.
		float controlScale = MobileJoystickLayout.GetControlScale(MobileJoystickConfig.Instance, width, height);
		float panelHeight = Terraria.Main.InGuideCraftMenu ? 400f : 360f;
		float heightLimit = Math.Max(1, height - 2 * TopInset - 244f * controlScale) / panelHeight;
		Scale = Math.Min(MobileUiScale.Pixels(width, height), Math.Min(widthLimit, heightLimit));
	}
	public Rectangle At(float x, float y, float w = 48, float h = 48) => new(
		SideInset + (int)MathF.Round(x * Scale), TopInset + (int)MathF.Round(y * Scale),
		Math.Max(1, (int)MathF.Round(w * Scale)), Math.Max(1, (int)MathF.Round(h * Scale)));
	public Rectangle Right(float x, float y, float w = 48, float h = 48) => At((Width - 2 * SideInset) / Scale - x - w, y, w, h);
	public InventoryElement Element(string id, Rectangle inherited)
	{
		if (profile?.InventoryElements?.TryGetValue(id, out var entry) != true || entry == null)
			return new(id, inherited);
		return new(id, MobileInterfaceLayoutProfile.Transform(entry, inherited, inherited, viewport, SafeViewport));
	}

	public InventoryElement LeftTab(int index) => Element($"LeftTab{index}", Apply(MobileInterfaceRegion.InventoryActions, At(0, 50 * index, 50, 50)));
	public InventoryElement RightTab(int index) => Element($"RightTab{index}", Apply(MobileInterfaceRegion.InventoryActions, RightTabDefault(index)));
	public Rectangle RightTabDefault(int index) => Right(0, 50 * index, 50, 50);
	public InventoryElement Armor(int slot, int kind) => Gear((slot < 3 || slot >= 8 ? 5 : 2) + 2 - kind,
		slot < 3 ? slot : slot >= 8 ? slot - 5 : slot - 3);
	public InventoryElement MiscEquipment(int slot, bool dye = false) => Gear(dye ? 0 : 1, slot);
	public InventoryElement ModEquipmentButton => Element("ModEquipment", WithinRight(MobileInterfaceRegion.Equipment, 230, 260, 44, 44));
	public InventoryElement InfoPhone => Element("InfoPhone", WithinRight(MobileInterfaceRegion.Equipment, 380, 260, 44, 44));
	public InventoryElement LoadoutButton => Element("Loadout", Apply(MobileInterfaceRegion.Equipment, Right(330, 260, 44, 44)));
	public InventoryElement Defense => Element("Defense", Apply(MobileInterfaceRegion.Equipment, Right(280, 260, 44, 44)));
	public InventoryElement Inventory(int slot)
	{
		Rectangle bounds = MobileJoystickConfig.Instance?.HotbarOrientation == MobileHotbarOrientation.Horizontal
			? InventoryCell(slot % 10, slot / 10)
			: InventoryDefault(slot);
		return Element(inventoryIds[slot], Apply(MobileInterfaceRegion.InventoryItems, bounds));
	}
	public Rectangle InventoryDefault(int slot) => InventoryCell(slot / 5, slot % 5);
	private Rectangle InventoryCell(int column, int row) => At(54 + column * 50, 4 + row * 50);
	public InventoryElement CoinAmmo(int slot) => Element(coinAmmoIds[slot - 50], Within(MobileInterfaceRegion.CoinAmmo, 572 + (slot >= 54 ? 50 : 0), 60 + (slot - 50) % 4 * 50, 44, 44));
	public InventoryElement Gear(int column, int row) => Element(gearIds[column][row], WithinRight(MobileInterfaceRegion.Equipment, 54 + (7 - column) * 50, 4 + row * 50));
	public InventoryElement Recipe(int index) => Element(recipeIds[index], CraftAt(54 + index / 5 * 50, 4 + index % 5 * 50));
	// Both tabs use the same saved action position. The editor presents the current tab's action.
	public InventoryElement CraftAction => Element("CraftAction", CraftAt(4, 260, 62, 62));
	public InventoryElement EquipmentVisibility => Element("EquipmentVisibility", WithinRight(MobileInterfaceRegion.Equipment, 76, 260, 44, 44));
	public Rectangle CraftAt(float x, float y, float w = 48, float h = 48) => WithinRight(MobileInterfaceRegion.Crafting, x, y, w, h);
	public InventoryElement CraftFilterButton(bool expanded) => Element("CraftFilter", CraftAt(expanded ? 380 : 130, 260, 44, 44));
	public InventoryElement CraftSearchButton(bool expanded) => Element("CraftSearch", CraftAt(expanded ? 330 : 80, 260, 44, 44));
	public InventoryElement CraftCategoryButton(int index, bool expanded) => Element($"CraftCategory{index}",
		CraftAt((expanded ? 404 : 154) - index % 3 * 50, 54 + index / 3 * 50, 46, 46));
	public Rectangle CraftCategoryPanel(bool expanded) => CraftAt(expanded ? 300 : 50, 50, 154, 204);
	public InventoryElement GuideClose => Element("GuideClose", Apply(MobileInterfaceRegion.Crafting, RightTabDefault(0)));
	public InventoryElement GuideMode => Element("GuideMode", CraftAt(76, 354, 218, 36));
	public InventoryElement CraftClearSearch(bool expanded) => Element("CraftClearSearch", CraftAt(expanded ? 76 : 176, 260, 44, 44));
	public InventoryElement CraftPrevious => Element("CraftPrevious", CraftAt(380, 312, 44, 32));
	public InventoryElement CraftNext => Element("CraftNext", CraftAt(230, 312, 44, 32));
	public Rectangle RecipeDetails(Rectangle anchor, float desiredWidth, float desiredHeight)
		// Saved layouts can put either column anywhere. The default bag edge is
		// not an available-width boundary after the user has moved the slots.
		=> ItemDetails(anchor, desiredWidth, desiredHeight);
	public Rectangle Within(MobileInterfaceRegion region, float x, float y, float w = 48, float h = 48)
		=> Apply(region, At(x, y, w, h));
	public Rectangle WithinRight(MobileInterfaceRegion region, float x, float y, float w = 48, float h = 48)
		=> Apply(region, Right(x, y, w, h));
	private const int ContainerColumns = 10, ContainerRows = 4, ContainerPitch = 50;
	private const int ContainerRight = 54, ContainerTop = 4, ContainerCellSize = 48;
	private const int ContainerGridWidth = (ContainerColumns - 1) * ContainerPitch + ContainerCellSize;
	private const int ContainerNameRight = ContainerRight + ContainerGridWidth + 4, ContainerNameWidth = 112;
	private const int ContainerActionsTop = ContainerTop + ContainerRows * ContainerPitch;
	private static int ContainerCellRight(int slot) => ContainerRight + (ContainerColumns - 1 - slot % ContainerColumns) * ContainerPitch;
	private static int ContainerCellTop(int slot) => ContainerTop + slot / ContainerColumns * ContainerPitch;
	public InventoryElement Container(int slot) => Element(containerIds[slot], WithinRight(MobileInterfaceRegion.Container,
		ContainerCellRight(slot), ContainerCellTop(slot), ContainerCellSize, ContainerCellSize));
	public Rectangle ContainerName => WithinRight(MobileInterfaceRegion.Container, ContainerNameRight, ContainerTop, ContainerNameWidth, 32);
	public InventoryElement ContainerAction(int index) => Element($"ContainerAction{index}", WithinRight(MobileInterfaceRegion.Container,
		ContainerRight + (index + 1) * ContainerPitch, ContainerActionsTop, 44, 44));
	public InventoryElement ContainerOption => Element("ContainerOption", WithinRight(MobileInterfaceRegion.Container, ContainerRight + 6 * ContainerPitch, ContainerActionsTop, 90, 44));
	public InventoryElement ContainerClose => Element("ContainerClose", WithinRight(MobileInterfaceRegion.Container, ContainerRight, ContainerActionsTop, 44, 44));
	public InventoryElement ShopClose => Element("ShopClose", Apply(MobileInterfaceRegion.Shop, RightTabDefault(0)));
	public Rectangle ShopArea => PlacedBounds(MobileInterfaceRegion.Shop);
	public InventoryElement ShopSlot(int slot) => Element(shopIds[slot], WithinRight(MobileInterfaceRegion.Shop, 54 + slot % 8 * 50, 4 + slot / 8 * 50));
	public InventoryElement ShopBuy => Element("ShopBuy", WithinRight(MobileInterfaceRegion.Shop, 4, 260, 62, 62));
	public InventoryElement ShopSell => Element("ShopSell", Within(MobileInterfaceRegion.InventoryActions, 8, 260, 62, 62));

	// Fill the gutter between grid cells. Individually placed slots use their displayed bounds.
	public Rectangle ContainerHit(int slot)
	{
		if (profile?.InventoryElements?.ContainsKey(containerIds[slot]) == true) return Container(slot);
		int right = ContainerCellRight(slot), top = ContainerCellTop(slot);
		int halfGap = (ContainerPitch - ContainerCellSize) / 2;
		Rectangle upperLeft = Right(right, top - halfGap, ContainerCellSize + halfGap, 1);
		Rectangle lowerRight = Right(right - ContainerPitch, top - halfGap + ContainerPitch, ContainerCellSize + halfGap, 1);
		return Apply(MobileInterfaceRegion.Container, new Rectangle(upperLeft.X, upperLeft.Y,
			lowerRight.X - upperLeft.X, lowerRight.Y - upperLeft.Y));
	}
	public Rectangle ItemDetails(Rectangle anchor, float desiredWidth, float desiredHeight)
	{
		int padding = Math.Max(1, (int)(6 * Scale));
		int left = SideInset + padding, right = Width - SideInset - padding;
		int width = Math.Max(1, Math.Min((int)Math.Min(desiredWidth, 360 * Scale), right - left));
		int height = Math.Max(1, Math.Min((int)desiredHeight, Math.Min(Height - padding * 2, (int)(340 * Scale))));
		int x = anchor.Center.X < Width / 2 ? anchor.Right + padding : anchor.Left - padding - width;
		int y = Math.Clamp(anchor.Top, padding, Math.Max(padding, Height - padding - height));
		return new Rectangle(Math.Clamp(x, left, Math.Max(left, right - width)), y, width, height);
	}
	public InventoryElement LeftAction(int index) => Element($"LeftAction{index}", Apply(MobileInterfaceRegion.InventoryActions, At(26 + index * 52, 260, 44, 44)));
	public InventoryElement Trash => Element("Trash", Within(MobileInterfaceRegion.InventoryActions, 512, 260, 44, 44));
	public InventoryElement SelectedAction => Element("SelectedAction", Within(MobileInterfaceRegion.InventoryActions, 8, 260, 62, 62));
	public Rectangle LeftActionDefault(int index) => At(26 + index * 52, 260, 44, 44);
	public InventoryElement InfoPanel {
		get {
			Rectangle phone = InfoPhone, safe = SafeViewport;
			int width = Math.Clamp(phone.Width * 6, 1, safe.Width);
			int height = Math.Clamp(phone.Height * 3, 1, safe.Height);
			int gap = Math.Max(1, phone.Height / 10);
			int x = Math.Clamp(phone.Left, safe.Left, safe.Right - width);
			int y = phone.Top - gap - height;
			if (y < safe.Top) y = phone.Bottom + gap;
			return Element("InfoPanel", new Rectangle(x, Math.Clamp(y, safe.Top, safe.Bottom - height), width, height));
		}
	}
	public Rectangle DifficultyButton => MobileCalamityUiSystem.DifficultyBounds;
	public Rectangle InventoryTools => Apply(MobileInterfaceRegion.InventoryActions, At(404, 204, 156, 52));
	public Rectangle AccessoryTool(int index) => Within(MobileInterfaceRegion.InventoryActions,
		312 - index % 2 * 254, 164 - index / 2 * 40, 248, 38);
	public InventoryElement InventoryTool(int index) => Element($"InventoryTool{index}", Within(MobileInterfaceRegion.InventoryActions, 408 + index * 50, 208, 44, 44));
	public InventoryElement Housing(int cell) => Element(housingIds[cell], Apply(MobileInterfaceRegion.Housing, InventoryDefault(cell)));
	public InventoryElement HousingPrevious => Element("HousingPrevious", Apply(MobileInterfaceRegion.Housing, LeftActionDefault(2)));
	public InventoryElement HousingNext => Element("HousingNext", Apply(MobileInterfaceRegion.Housing, LeftActionDefault(4)));
	public InventoryElement PvpToggle => Element("PvpToggle", Within(MobileInterfaceRegion.Pvp, 62, 28, 54, 60));
	public InventoryElement Team(int index) => Element($"Team{index}", Within(MobileInterfaceRegion.Pvp, 148 + index % 3 * 56, 28 + index / 3 * 56));
	public InventoryElement ReforgeSlot => Element("ReforgeSlot", WithinRight(MobileInterfaceRegion.Reforge, 90, 62, 62, 62));
	public InventoryElement ReforgeAction => Element("ReforgeAction", WithinRight(MobileInterfaceRegion.Reforge, 192, 62, 128, 62));
	public InventoryElement ReforgeClose => Element("ReforgeClose", Apply(MobileInterfaceRegion.Reforge, RightTabDefault(0)));
	public InventoryElement SplitInput => Element("SplitInput", Within(MobileInterfaceRegion.StackSplit, 108, 208, 44, 44));
	public InventoryElement SplitOutput => Element("SplitOutput", Within(MobileInterfaceRegion.StackSplit, 314, 208, 44, 44));
	public InventoryElement SplitTrack => Element("SplitTrack", Within(MobileInterfaceRegion.StackSplit, 162, 225, 142, 12));
	public Rectangle RightAction(int index) => Apply(MobileInterfaceRegion.InventoryActions, Right(4 + index * 50, 260, 44, 44));
	public Rectangle RightActionDefault(int index) => Right(4 + index * 50, 260, 44, 44);
	public Rectangle LeftArea => At(0, 0, 670, 355);
	public Rectangle RightArea(bool container) => Right(0, 0, container ? 560 : 460, 355);

	public Rectangle RegionBounds(MobileInterfaceRegion region) => region switch {
		MobileInterfaceRegion.InventoryItems => At(54, 4, 498, 248),
		MobileInterfaceRegion.CoinAmmo => At(572, 60, 94, 194),
		MobileInterfaceRegion.InventoryActions => new Rectangle(SideInset, TopInset, SafeViewport.Width,
			Math.Max(1, (int)MathF.Round(355 * Scale))),
		MobileInterfaceRegion.Equipment => Right(0, 0, 460, 355),
		MobileInterfaceRegion.Housing => At(54, 4, 498, 342),
		MobileInterfaceRegion.Pvp => At(62, 28, 246, 104),
		MobileInterfaceRegion.Container => Right(ContainerRight, ContainerTop, ContainerNameRight + ContainerNameWidth - ContainerRight, ContainerActionsTop + 44 - ContainerTop),
		MobileInterfaceRegion.Shop => Right(0, 0, 452, 322),
		MobileInterfaceRegion.Reforge => Right(0, 0, 374, 186),
		MobileInterfaceRegion.StackSplit => At(104, 200, 258, 60),
		MobileInterfaceRegion.Chat or MobileInterfaceRegion.Emotes => MobileChatLayout.DefaultBounds(region, Width, Height),
		MobileInterfaceRegion.PerformanceHud => MobilePerformanceHud.DefaultBounds(Width, Height),
		MobileInterfaceRegion.Minimap => MobileJoystickLayout.DefaultMinimapBounds(MobileJoystickConfig.Instance, Width, Height),
		MobileInterfaceRegion.Life or MobileInterfaceRegion.Mana or MobileInterfaceRegion.Buffs or MobileInterfaceRegion.InfoDisplays => MobileResourceLayoutSystem.DefaultBounds(region, Width, Height),
		MobileInterfaceRegion.Crafting => Right(0, 0, 460, 400),
		_ => new Rectangle(0, 0, Width, Height)
	};

	public Rectangle PlacedBounds(MobileInterfaceRegion region) => Apply(region, RegionBounds(region));

	public Rectangle Apply(MobileInterfaceRegion region, Rectangle rectangle)
	{
		if (profile == null || !profile.Has(region)) return rectangle;
		return MobileInterfaceLayoutProfile.Transform(profile.Get(region), rectangle, RegionBounds(region), viewport, SafeViewport);
	}
}
