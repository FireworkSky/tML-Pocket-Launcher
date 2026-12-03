using System.Reflection;
using MonoMod.RuntimeDetour;

namespace MobileLauncher.Bootstrap.Compatibility;

internal static class AndroidVirtualDelegates
{
    private delegate Delegate Bind(MethodInfo method, Type delegateType, object? target);

    internal static IDisposable Install(Assembly game)
    {
        var runtimeMethod = typeof(object).GetMethod(nameof(ToString))!.GetType();
        var bind = runtimeMethod.GetMethod(nameof(MethodInfo.CreateDelegate), [typeof(Type), typeof(object)])!;
        return new Hook(bind, (Func<Bind, MethodInfo, Type, object?, Delegate>)BindGameMethod);

        Delegate BindGameMethod(Bind next, MethodInfo method, Type delegateType, object? target)
        {
            // tML builds its hook lists by comparing the closed delegate's Method to
            // the base declaration. Android CoreCLR 11 can return the base for both.
            var owner = method.DeclaringType;
            if (target is not null && owner?.Assembly == game && owner != target.GetType() &&
                method.IsVirtual && !method.IsFinal && !method.IsGenericMethod && owner.IsInstanceOfType(target))
            {
                method = ResolveOverride(method, owner, target.GetType());
            }
            return next(method, delegateType, target);
        }
    }

    private static MethodInfo ResolveOverride(MethodInfo method, Type owner, Type target)
    {
        if (owner.IsInterface)
        {
            var map = target.GetInterfaceMap(owner);
            var index = Array.IndexOf(map.InterfaceMethods, method);
            return index >= 0 ? map.TargetMethods[index] : method;
        }

        var slot = method.GetBaseDefinition();
        const BindingFlags flags = BindingFlags.Instance | BindingFlags.Public |
            BindingFlags.NonPublic | BindingFlags.DeclaredOnly;
        for (var type = target; type != null && type != owner; type = type.BaseType)
        {
            foreach (var candidate in type.GetMethods(flags))
                if (candidate.IsVirtual && candidate.GetBaseDefinition() == slot) return candidate;
        }
        return method;
    }
}
