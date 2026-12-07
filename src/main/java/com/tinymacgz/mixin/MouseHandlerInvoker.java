package com.tinymacgz.mixin;

import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(MouseHandler.class)
public interface MouseHandlerInvoker {
    @Invoker("onButton")
    void tinymacgz$invokeOnButton(long window, MouseButtonInfo buttonInfo, int action);

    @Invoker("onMove")
    void tinymacgz$invokeOnMove(long window, double xpos, double ypos);

    @Invoker("onScroll")
    void tinymacgz$invokeOnScroll(long window, double xoffset, double yoffset);
}
