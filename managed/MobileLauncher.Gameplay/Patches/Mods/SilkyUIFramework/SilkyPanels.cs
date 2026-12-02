using System;
using System.Collections;
using System.Collections.Generic;
using System.Reflection;
using Microsoft.Xna.Framework;
using Terraria;
using Terraria.ModLoader;
using Terraria.UI;

namespace MobileJoystick;

public sealed partial class MobileExternalUiSystem
{
	private static List<(object Ui, float Scale, string Name)> visibleSilkyPanels = new(), drawingSilkyPanels = new();
	private static Type silkyLayerType;
	private static MethodInfo silkyGetElement;
	private static PropertyInfo silkyUi, silkyRoot, silkyEnabled, silkyInteractable;

	private static PropertyInfo silkyChildren, silkyIgnoresMouse, silkyDisablesMouse;
	private static FieldInfo silkyBounds;
	private static PropertyInfo silkyBoundsX, silkyBoundsY, silkyBoundsWidth, silkyBoundsHeight;

	private static void FindSilkyBounds(Type rootType)
	{
		silkyChildren = rootType?.GetProperty("ElementsInOrder", Flags);
		silkyIgnoresMouse = rootType?.GetProperty("IgnoreMouseInteraction");
		silkyDisablesMouse = rootType?.GetProperty("DisableMouseInteraction");
		silkyBounds = rootType?.GetField("Bounds");
		Type boundsType = silkyBounds?.FieldType;
		silkyBoundsX = boundsType?.GetProperty("X");
		silkyBoundsY = boundsType?.GetProperty("Y");
		silkyBoundsWidth = boundsType?.GetProperty("Width");
		silkyBoundsHeight = boundsType?.GetProperty("Height");
	}

	private static void FindSilkyPanels()
	{
		if (ModLoader.TryGetMod("SilkyUIFramework", out Mod silky)) {
			silkyLayerType = silky.Code.GetType("SilkyUIFramework.SilkyUILayer");
			silkyUi = silkyLayerType?.GetProperty("SilkyUI", BindingFlags.NonPublic | BindingFlags.Instance);
			silkyRoot = silkyUi?.PropertyType.GetProperty("RootNode");
			Type rootType = silkyRoot?.PropertyType;
			FindSilkyBounds(rootType);
			silkyEnabled = rootType?.GetProperty("Enabled");
			silkyInteractable = rootType?.GetProperty("IsInteractable");
			// The framework's public HitTest also changes Terraria's global zoom.
			silkyGetElement = rootType?.GetMethod("GetElementAt", [typeof(Vector2)]);
		}
	}

	private static void UnloadSilkyPanels()
	{
		silkyLayerType = null;
		silkyGetElement = null;
		silkyUi = silkyRoot = silkyEnabled = silkyInteractable = null;
		FindSilkyBounds(null);
	}

	private static void RecordSilkyLayer(GameInterfaceLayer layer)
	{
		if (drawingUiLayer != null && silkyLayerType?.IsInstanceOfType(layer) == true && silkyUi?.GetValue(layer) is object ui)
			drawingSilkyPanels.Add((ui, Main.UIScale, layer.Name));
	}

	private static void CollectSilkyBounds(List<ExternalUiBounds> result, Rectangle screen)
	{
		foreach (var (ui, scale, name) in drawingSilkyPanels) {
			object root = silkyRoot?.GetValue(ui);
			if (root != null && silkyEnabled?.GetValue(root) is true && silkyInteractable?.GetValue(root) is true)
				CollectSilkyChildren(result, root, name, scale, screen);
		}
	}

	private static void CollectSilkyChildren(List<ExternalUiBounds> result, object root, string name, float scale, Rectangle screen)
	{
		if (silkyChildren?.DeclaringType?.IsInstanceOfType(root) != true || silkyChildren.GetValue(root) is not IEnumerable children)
			return;
		foreach (object child in children) {
			if (silkyDisablesMouse?.GetValue(child) is true || silkyBounds?.GetValue(child) is not object box
				|| silkyBoundsX?.GetValue(box) is not float x || silkyBoundsY?.GetValue(box) is not float y
				|| silkyBoundsWidth?.GetValue(box) is not float width || silkyBoundsHeight?.GetValue(box) is not float height)
				continue;
			Rectangle bounds = ScreenBounds(x, y, width, height, scale);
			if (CoversViewport(bounds, screen) || silkyIgnoresMouse?.GetValue(child) is true)
				CollectSilkyChildren(result, child, name, scale, screen);
			else AddBounds(result, name, bounds, screen);
		}
	}

	private static bool HitsSilkyPanel(List<(object Ui, float Scale, string Name)> panels, Vector2 point)
	{
		foreach (var (ui, scale, _) in panels) {
			object root = silkyRoot?.GetValue(ui);
			if (root != null && silkyEnabled?.GetValue(root) is true && silkyInteractable?.GetValue(root) is true
				&& silkyGetElement?.Invoke(root, [point / scale]) is object hit && !ReferenceEquals(root, hit)) {
				if (silkyIgnoresMouse?.GetValue(hit) is true || silkyDisablesMouse?.GetValue(hit) is true) continue;
				if (silkyBounds?.DeclaringType?.IsInstanceOfType(hit) == true && silkyBounds.GetValue(hit) is object box
					&& silkyBoundsX?.GetValue(box) is float x && silkyBoundsY?.GetValue(box) is float y
					&& silkyBoundsWidth?.GetValue(box) is float w && silkyBoundsHeight?.GetValue(box) is float h
					&& CoversViewport(ScreenBounds(x, y, w, h, scale), new Rectangle(0, 0,
						Terraria.GameInput.PlayerInput.RealScreenWidth, Terraria.GameInput.PlayerInput.RealScreenHeight))) continue;
				return true;
			}
		}
		return false;
	}
}
