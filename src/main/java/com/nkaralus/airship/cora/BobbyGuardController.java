package com.nkaralus.airship.cora;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * Area Guard Mode (`"Cora, defend this area"` -> Bobby Guardian Robot Wolf Sentry).
 */
public final class BobbyGuardController {
    public enum Form { PAPILLON, GUARDIAN_WOLF }

    private Form form = Form.PAPILLON;
    private boolean guarding = false;
    private BlockPos guardPost = BlockPos.ZERO;
    private double guardRadius = 16.0;

    public void startDefending(BlockPos post, double radius) {
        this.form = Form.GUARDIAN_WOLF;
        this.guarding = true;
        this.guardPost = post;
        this.guardRadius = Math.max(4.0, radius);
    }

    public void standDown() {
        this.guarding = false;
        this.form = Form.PAPILLON;
    }

    public int interceptHostiles(ServerLevel level) {
        if (!guarding || level == null) return 0;
        AABB box = new AABB(guardPost).inflate(guardRadius);
        List<Monster> hostiles = level.getEntitiesOfClass(Monster.class, box, Monster::isAlive);
        int eliminated = 0;
        for (Monster m : hostiles) {
            m.hurt(level.damageSources().generic(), 100.0f);
            eliminated++;
        }
        return eliminated;
    }

    public Form getForm() { return form; }
    public boolean isGuarding() { return guarding; }
    public BlockPos getGuardPost() { return guardPost; }
}
