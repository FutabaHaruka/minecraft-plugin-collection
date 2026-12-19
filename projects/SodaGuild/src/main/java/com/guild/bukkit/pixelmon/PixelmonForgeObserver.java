package com.guild.bukkit.pixelmon;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;

/**
 * Registers one late observer on the native Forge listener list of Pixelmon's event bus.
 *
 * <p>Verified layout (Pixelmon 8.4.2 + CatServer): {@code Pixelmon.EVENT_BUS} is a
 * {@code public static final EventBus} with a private {@code int busID}; {@code Event
 * .getListenerList()} is the shared {@code ListenerList} of the whole Forge event hierarchy,
 * whose {@code register(int, EventPriority, IEventListener)} rebuilds the listener array, so a
 * listener registered while CatServer dispatches the Bukkit wrapper is part of that same post
 * and {@code EventPriority.LOWEST} is invoked last. The priority enum and the listener
 * interface are taken from the native {@code register} signature instead of being named here;
 * nothing is linked at load time.</p>
 */
final class PixelmonForgeObserver implements PixelmonMoveSkillCooldown.LateObserver {

    /** Resolves the native bus id; the production source reflects {@code Pixelmon.EVENT_BUS.busID}. */
    interface BusIdSource {
        int resolve() throws Exception;
    }

    static final BusIdSource PIXELMON_EVENT_BUS = new BusIdSource() {
        @Override
        public int resolve() throws Exception {
            Class<?> pixelmon = Class.forName("com.pixelmonmod.pixelmon.Pixelmon", false,
                    PixelmonForgeObserver.class.getClassLoader());
            Field eventBus = pixelmon.getField("EVENT_BUS");
            if (!Modifier.isStatic(eventBus.getModifiers())) {
                throw new NoSuchFieldException("Pixelmon.EVENT_BUS is not static");
            }
            Object bus = eventBus.get(null);
            if (bus == null) throw new IllegalStateException("Pixelmon.EVENT_BUS is null");
            Field busID = field(bus.getClass(), "busID");
            if (busID == null) throw new NoSuchFieldException("EventBus.busID");
            if (busID.getType() != int.class || Modifier.isStatic(busID.getModifiers())) {
                throw new NoSuchFieldException("EventBus.busID is not an instance int");
            }
            busID.setAccessible(true);
            return busID.getInt(bus);
        }
    };

    private final BusIdSource busIds;
    private volatile boolean installed;
    private Object listenerList;
    private Class<?> listenerType;
    private Object listener;
    private int busID;

    PixelmonForgeObserver() {
        this(PIXELMON_EVENT_BUS);
    }

    PixelmonForgeObserver(BusIdSource busIds) {
        if (busIds == null) throw new NullPointerException("busIds");
        this.busIds = busIds;
    }

    @Override
    public void install(Object useEvent, PixelmonMoveSkillCooldown.EventSink sink) throws Exception {
        if (installed) return;
        if (useEvent == null) throw new NullPointerException("useEvent");
        if (sink == null) throw new NullPointerException("sink");
        Object list = useEvent.getClass().getMethod("getListenerList").invoke(useEvent);
        if (list == null) throw new NoSuchFieldException("Event.getListenerList() returned null");
        Method register = registerMethod(list.getClass());
        Class<?> listenerInterface = register.getParameterTypes()[2];
        Object lowest = enumConstant(register.getParameterTypes()[1], "LOWEST");
        int id = busIds.resolve();
        ClassLoader loader = listenerInterface.getClassLoader();
        Object proxy = Proxy.newProxyInstance(
                loader == null ? PixelmonForgeObserver.class.getClassLoader() : loader,
                new Class<?>[]{listenerInterface}, new Handler(sink));
        register.invoke(list, Integer.valueOf(id), lowest, proxy);
        this.listenerList = list;
        this.listenerType = listenerInterface;
        this.listener = proxy;
        this.busID = id;
        this.installed = true;
    }

    @Override
    public void uninstall() {
        if (!installed) return;
        Object list = listenerList;
        Class<?> type = listenerType;
        Object proxy = listener;
        int id = busID;
        installed = false;
        listenerList = null;
        listenerType = null;
        listener = null;
        try {
            unregisterMethod(list.getClass(), type).invoke(list, Integer.valueOf(id), proxy);
        } catch (Throwable error) {
            throw new IllegalStateException("ListenerList.unregister failed: " + error, error);
        }
    }

    boolean isInstalled() {
        return installed;
    }

    /** {@code register(int, EventPriority, IEventListener)} found by shape, not by type names. */
    private static Method registerMethod(Class<?> listClass) throws NoSuchMethodException {
        for (Method method : listClass.getMethods()) {
            if (!"register".equals(method.getName())) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 3 || types[0] != int.class) continue;
            if (!types[1].isEnum() || !types[2].isInterface()) continue;
            return method;
        }
        throw new NoSuchMethodException(listClass.getName() + ".register(int, EventPriority, IEventListener)");
    }

    private static Method unregisterMethod(Class<?> listClass, Class<?> listenerInterface)
            throws NoSuchMethodException {
        for (Method method : listClass.getMethods()) {
            if (!"unregister".equals(method.getName())) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length == 2 && types[0] == int.class && types[1] == listenerInterface) return method;
        }
        throw new NoSuchMethodException(listClass.getName() + ".unregister(int, IEventListener)");
    }

    private static Object enumConstant(Class<?> type, String name) throws NoSuchFieldException {
        if (!type.isEnum()) throw new NoSuchFieldException(type.getName() + " is not an enum");
        for (Object constant : type.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) return constant;
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private static Field field(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // keep walking up
            }
        }
        return null;
    }

    /** Forwards the native listener call to the sink; never throws into the event dispatch. */
    private static final class Handler implements InvocationHandler {

        private final PixelmonMoveSkillCooldown.EventSink sink;

        Handler(PixelmonMoveSkillCooldown.EventSink sink) {
            this.sink = sink;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("invoke".equals(name)) {
                if (args != null && args.length == 1) {
                    try {
                        sink.accept(args[0]);
                    } catch (Throwable ignored) {
                        // The observer must never break the native event dispatch.
                    }
                }
                return null;
            }
            if ("equals".equals(name)) {
                return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
            }
            if ("hashCode".equals(name)) return Integer.valueOf(System.identityHashCode(proxy));
            if ("toString".equals(name)) return "SodaGuildMoveSkillLateObserver";
            return null;
        }
    }
}
