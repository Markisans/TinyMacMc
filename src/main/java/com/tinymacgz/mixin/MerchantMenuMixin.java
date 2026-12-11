package com.tinymacgz.mixin;

import com.tinymacgz.preset.AutoTradeManager;
import net.minecraft.world.inventory.MerchantMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MerchantMenu.class)
public class MerchantMenuMixin {

    @Inject(method = "setSelectionHint", at = @At("TAIL"), require = 0)
    private void tinymacgz$onSelectTrade(int offerIndex, CallbackInfo ci) {
        AutoTradeManager.getInstance().onManualOfferSelected(offerIndex);
    }
}
