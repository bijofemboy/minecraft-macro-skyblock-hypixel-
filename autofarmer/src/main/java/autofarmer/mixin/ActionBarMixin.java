package autofarmer.mixin;

import autofarmer.ScreenText;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fabric API reports titles and subtitles, but not this kind of action bar text. */
@Mixin(ClientPacketListener.class)
abstract class ActionBarMixin {
	@Inject(method = "setActionBarText", at = @At("HEAD"))
	private void autofarmer$seen(ClientboundSetActionBarTextPacket packet, CallbackInfo info) {
		ScreenText.seen(packet.text());
	}
}
