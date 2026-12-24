package org.webtrade.atlasmapextended.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Small themed icon button on the title screen (map atlas, settings). */
public class TitleButton extends AbstractWidget {
    private final String icon;
    private final Runnable onPress;

    public TitleButton(int x, int y, String icon, Component label, Runnable onPress) {
        super(x, y, 20, 20, label);
        this.icon = icon;
        this.onPress = onPress;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) {
        Paper.iconButton(g, Paper.tool(icon), getX(), getY(), 20, isHoveredOrFocused(), false);
        if (isHovered()) {
            Minecraft mc = Minecraft.getInstance();
            Paper.tooltip(g, mc.font, getMessage(), mx, my,
                    mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
        }
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean doubleClick) {
        Paper.pageTurn();
        onPress.run();
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput out) {
        defaultButtonNarrationText(out);
    }
}
