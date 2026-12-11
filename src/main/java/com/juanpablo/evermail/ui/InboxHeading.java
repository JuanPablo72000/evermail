package com.juanpablo.evermail.ui;

import javafx.scene.layout.FlowPane;

/** Centers the folder label in the free part of its row after laying out the search controls. */
public final class InboxHeading extends FlowPane {
    @Override protected void layoutChildren() {
        super.layoutChildren();
        var children = getManagedChildren();
        if (children.size() != 2) return;
        var title = children.getFirst();
        var controls = children.getLast();
        double left = snappedLeftInset();
        double right = getWidth() - snappedRightInset();
        var titleBounds = title.getBoundsInParent();
        var controlBounds = controls.getBoundsInParent();
        if (titleBounds.getMinY() < controlBounds.getMaxY() && controlBounds.getMinY() < titleBounds.getMaxY()) {
            right = controlBounds.getMinX() - snapSpaceX(getHgap());
        }
        double centered = left + Math.max(0, right - left - titleBounds.getWidth()) / 2;
        title.relocate(snapPositionX(centered), title.getLayoutY());
    }
}
