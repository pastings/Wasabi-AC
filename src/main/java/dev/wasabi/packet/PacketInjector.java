package dev.wasabi.packet;

import dev.wasabi.logging.WasabiLogger;
import dev.wasabi.player.PlayerData;
import org.bukkit.entity.Player;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dedicated packet integration layer (no ProtocolLib).
 * <p>
 * A handler is inserted into each player's Netty pipeline directly before Minecraft's "packet_handler".
 * Because Wasabi is compiled only against the Bukkit API, the handler is a {@link Proxy} implementing Netty's
 * {@code ChannelInboundHandler} and {@code ChannelOutboundHandler} interfaces, loaded from the server's class loader.
 * Every call not handled explicitly is forwarded unchanged to the next handler, so the pipeline behaves exactly as
 * if Wasabi were not present. Exceptions in Wasabi code are logged and never break the connection.
 */
public final class PacketInjector {

    public static final String HANDLER_NAME = "wasabi_handler";

    /** Callback implemented by the packet processor. Runs on the player's Netty event loop. */
    public interface Handler {
        /** @return false to drop the inbound packet. */
        boolean inbound(PlayerData data, Object packet, Object channel);

        /** Observes an outbound packet; may write extra packets through {@code writer}. */
        void outbound(PlayerData data, Object packet, ExtraWriter writer);
    }

    /** Lets the outbound hook write additional packets right after the current one, in order. */
    public interface ExtraWriter {
        void write(Object packet);
    }

    private final WasabiLogger logger;
    private final Handler handler;
    private final Map<Object, Object> injected = new ConcurrentHashMap<Object, Object>();
    private volatile Method ctxFireChannelRead, ctxWrite, ctxWrite1;
    private volatile Class<?> ctxClass;
    private final Map<String, Method> forwardCache = new ConcurrentHashMap<String, Method>();

    public PacketInjector(WasabiLogger logger, Handler handler) {
        this.logger = logger;
        this.handler = handler;
    }

    public void inject(Player player, PlayerData data) {
        Object channel;
        try {
            channel = NMS.getChannel(player);
        } catch (ReflectiveOperationException e) {
            logger.error("Could not obtain the network channel of " + player.getName(), e);
            return;
        }
        if (channel == null) return;
        try {
            ClassLoader cl = channel.getClass().getClassLoader();
            Class<?> inbound = Class.forName("io.netty.channel.ChannelInboundHandler", false, cl);
            Class<?> outbound = Class.forName("io.netty.channel.ChannelOutboundHandler", false, cl);
            Class<?> handlerType = Class.forName("io.netty.channel.ChannelHandler", false, cl);
            if (ctxClass == null) {
                Class<?> ctx = Class.forName("io.netty.channel.ChannelHandlerContext", false, cl);
                Class<?> promise = Class.forName("io.netty.channel.ChannelPromise", false, cl);
                ctxFireChannelRead = ctx.getMethod("fireChannelRead", Object.class);
                ctxWrite = ctx.getMethod("write", Object.class, promise);
                ctxWrite1 = ctx.getMethod("write", Object.class);
                ctxClass = ctx;
            }
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{inbound, outbound}, new ProxyHandler(data, channel));
            Object pipeline = channel.getClass().getMethod("pipeline").invoke(channel);
            Class<?> pipeType = Class.forName("io.netty.channel.ChannelPipeline", false, cl);
            Method get = pipeType.getMethod("get", String.class);
            if (get.invoke(pipeline, HANDLER_NAME) != null) {
                pipeType.getMethod("remove", String.class).invoke(pipeline, HANDLER_NAME);
            }
            if (get.invoke(pipeline, "packet_handler") == null) {
                logger.warn("[Wasabi] " + player.getName() + " has no packet_handler in the pipeline; packet checks disabled for them.");
                return;
            }
            pipeType.getMethod("addBefore", String.class, String.class, handlerType).invoke(pipeline, "packet_handler", HANDLER_NAME, proxy);
            injected.put(channel, proxy);
            data.setChannel(channel);
        } catch (InvocationTargetException e) {
            logger.error("Failed to inject packet handler for " + player.getName(), e.getCause());
        } catch (ReflectiveOperationException e) {
            logger.error("Failed to inject packet handler for " + player.getName(), e);
        }
    }

    public void uninject(Object channel) {
        if (channel == null) return;
        if (injected.remove(channel) == null) return;
        try {
            ClassLoader cl = channel.getClass().getClassLoader();
            Object pipeline = channel.getClass().getMethod("pipeline").invoke(channel);
            Class<?> pipeType = Class.forName("io.netty.channel.ChannelPipeline", false, cl);
            if (pipeType.getMethod("get", String.class).invoke(pipeline, HANDLER_NAME) != null) {
                pipeType.getMethod("remove", String.class).invoke(pipeline, HANDLER_NAME);
            }
        } catch (InvocationTargetException e) {
            // Channel already closed / handler already gone: expected during disconnects.
            if (!(e.getCause() instanceof java.util.NoSuchElementException)) {
                logger.error("Failed to remove packet handler", e.getCause());
            }
        } catch (ReflectiveOperationException e) {
            logger.error("Failed to remove packet handler", e);
        }
    }

    public void uninjectAll() {
        for (Object ch : injected.keySet().toArray()) uninject(ch);
    }

    public int injectedCount() {
        return injected.size();
    }

    private volatile Method eventLoopMethod, executeMethod;

    /** Runs a task on the channel's Netty event loop (the thread that writes its packets, in order). */
    public void runOnLoop(Object channel, Runnable task) throws ReflectiveOperationException {
        Method el = eventLoopMethod;
        if (el == null) eventLoopMethod = el = channel.getClass().getMethod("eventLoop");
        Object loop = el.invoke(channel);
        Method ex = executeMethod;
        if (ex == null) executeMethod = ex = loop.getClass().getMethod("execute", Runnable.class);
        ex.invoke(loop, task);
    }

    /** Writes a packet to a channel from any thread (Netty schedules it onto the event loop). */
    public void writeAndFlush(Object channel, Object packet) throws ReflectiveOperationException {
        channel.getClass().getMethod("writeAndFlush", Object.class).invoke(channel, packet);
    }

    private Method forward(String name, Class<?>[] params) throws NoSuchMethodException {
        StringBuilder key = new StringBuilder(name);
        for (Class<?> c : params) key.append(',').append(c.getName());
        String k = key.toString();
        Method m = forwardCache.get(k);
        if (m == null) {
            m = ctxClass.getMethod(name, params);
            forwardCache.put(k, m);
        }
        return m;
    }

    private final class ProxyHandler implements InvocationHandler {
        private final PlayerData data;
        private final Object channel;

        ProxyHandler(PlayerData data, Object channel) {
            this.data = data;
            this.channel = channel;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                if (name.equals("hashCode")) return System.identityHashCode(proxy);
                if (name.equals("equals")) return proxy == args[0];
                if (name.equals("toString")) return "WasabiPacketHandler[" + data.getName() + "]";
                return null;
            }
            if (name.equals("handlerAdded") || name.equals("handlerRemoved")) return null;
            final Object ctx = args[0];
            try {
                if (name.equals("channelRead")) {
                    Object msg = args[1];
                    boolean pass = true;
                    try {
                        pass = handler.inbound(data, msg, channel);
                    } catch (Throwable t) {
                        logger.error("Error processing inbound packet " + msg.getClass().getSimpleName() + " from " + data.getName(), t);
                    }
                    if (pass) ctxFireChannelRead.invoke(ctx, msg);
                    return null;
                }
                if (name.equals("write")) {
                    Object msg = args[1];
                    ctxWrite.invoke(ctx, msg, args[2]);
                    try {
                        handler.outbound(data, msg, new ExtraWriter() {
                            @Override
                            public void write(Object packet) {
                                try {
                                    ctxWrite1.invoke(ctx, packet);
                                } catch (ReflectiveOperationException e) {
                                    logger.error("Failed to write extra packet", e);
                                }
                            }
                        });
                    } catch (Throwable t) {
                        logger.error("Error processing outbound packet " + msg.getClass().getSimpleName() + " to " + data.getName(), t);
                    }
                    return null;
                }
                // Generic forwarding for every other inbound/outbound event.
                Class<?>[] all = method.getParameterTypes();
                Class<?>[] rest = new Class<?>[all.length - 1];
                System.arraycopy(all, 1, rest, 0, rest.length);
                Object[] restArgs = new Object[rest.length];
                System.arraycopy(args, 1, restArgs, 0, rest.length);
                String target;
                if (name.equals("exceptionCaught")) target = "fireExceptionCaught";
                else if (name.equals("userEventTriggered")) target = "fireUserEventTriggered";
                else if (name.startsWith("channel")) target = "fire" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
                else target = name; // bind, connect, disconnect, close, deregister, read, flush
                forward(target, rest).invoke(ctx, restArgs);
                return null;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
