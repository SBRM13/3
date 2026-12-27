package net.gta5phone;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Client-side controller for Los Santos Customs:
 * - Tracks current animation phase (0 = inactive, 1 = entering, 2 = tuning UI open, 3 = exiting)
 * - Smoothly eases camera position and rotation across all phases (no jarring snaps)
 * - Allows free 360-degree camera orbiting around the car when holding Right Mouse Button (RMB)
 * - Hides HUD / hotbar and hand during the garage sequence
 */
public final class GarageClientController {
    private static int phase = 0; // 0=inactive, 1=entering, 2=tuning, 3=exiting
    private static double spotX, spotY, spotZ;
    private static int dirX = 0, dirZ = 1;
    private static FullCarTuning initialTuning = FullCarTuning.DEFAULT;

    // Smooth camera orbit state (controlled with Right Mouse Button drag)
    private static float targetOrbitYaw = 42.0f;
    private static float targetOrbitPitch = 19.0f;
    private static float smoothOrbitYaw = 42.0f;
    private static float smoothOrbitPitch = 19.0f;
    private static float smoothDist = 4.65f;
    private static float targetDist = 4.65f;

    private static Vec3d currentCamPos = null;
    private static Vec3d currentLookAt = null;
    private static long lastNanos = System.nanoTime();

    private static boolean prevHudHidden = false;
    private static boolean hudOverridden = false;

    private GarageClientController() {
    }

    public static void registerClientReceivers() {
        ClientPlayNetworking.registerGlobalReceiver(GarageNetwork.SyncSavedCarConfigPayload.ID, (payload, ctx) ->
                ctx.client().execute(() -> {
                    FullCarTuning full = payload.tuning().normalized();
                    RaceLobbyData.setLocalCarConfig(full.primaryColor(), full.secondaryColor(), full.emblemId());
                    if (ctx.client().player != null) {
                        RaceTrackManager.setPlayerCarConfig(ctx.client().player.getUuid(),
                                full.primaryColor(), full.secondaryColor(), full.emblemId());
                    }
                }));

        ClientPlayNetworking.registerGlobalReceiver(GarageNetwork.GarageStatePayload.ID, (payload, ctx) ->
                ctx.client().execute(() -> handleStateUpdate(ctx.client(), payload)));
    }

    private static void handleStateUpdate(MinecraftClient client, GarageNetwork.GarageStatePayload p) {
        int prevPhase = phase;
        phase = p.phase();
        spotX = p.spotX();
        spotY = p.spotY();
        spotZ = p.spotZ();
        dirX = p.dirX();
        dirZ = p.dirZ();
        initialTuning = p.tuning().normalized();

        if (client == null) {
            return;
        }

        if (phase == 1) {
            PhoneState.forceClose();
            if (!hudOverridden) {
                prevHudHidden = client.options.hudHidden;
                hudOverridden = true;
            }
            client.options.hudHidden = true;
            if (client.currentScreen != null) {
                client.setScreen(null);
            }
            // Initialize smooth entry orbit angle facing the car's front-right 3/4 view
            float baseYaw = (float) Math.toDegrees(Math.atan2(dirX, -dirZ));
            targetOrbitYaw = baseYaw + 38.0f;
            targetOrbitPitch = 18.0f;
            targetDist = 5.0f;
            if (prevPhase == 0) {
                smoothOrbitYaw = targetOrbitYaw + 18.0f;
                smoothOrbitPitch = 24.0f;
                smoothDist = 5.8f;
                currentCamPos = null;
                currentLookAt = null;
                lastNanos = System.nanoTime();
            }
        } else if (phase == 2) {
            if (!hudOverridden) {
                prevHudHidden = client.options.hudHidden;
                hudOverridden = true;
            }
            client.options.hudHidden = true;
            targetDist = 4.45f;
            targetOrbitPitch = 17.0f;
            client.setScreen(new GarageTuningScreen(initialTuning));
        } else if (phase == 3) {
            if (client.currentScreen instanceof GarageTuningScreen) {
                client.setScreen(null);
            }
            if (hudOverridden) {
                client.options.hudHidden = true;
            }
            float outYaw = (float) Math.toDegrees(Math.atan2(-dirX, dirZ));
            targetOrbitYaw = outYaw + 34.0f;
            targetOrbitPitch = 19.0f;
            targetDist = 5.6f;
        } else {
            if (client.currentScreen instanceof GarageTuningScreen) {
                client.setScreen(null);
            }
            if (hudOverridden) {
                client.options.hudHidden = prevHudHidden;
                hudOverridden = false;
            }
            currentCamPos = null;
            currentLookAt = null;
        }
    }

    public static void addOrbitDelta(double deltaX, double deltaY) {
        targetOrbitYaw += (float) (deltaX * 0.45);
        targetOrbitPitch = MathHelper.clamp(targetOrbitPitch + (float) (deltaY * 0.32), 6.0f, 52.0f);
    }

    public static void resetCameraOrbit() {
        float baseYaw = (float) Math.toDegrees(Math.atan2(dirX, -dirZ));
        targetOrbitYaw = baseYaw + 38.0f;
        targetOrbitPitch = 17.0f;
        targetDist = 4.45f;
    }

    public static boolean isActive() {
        return phase != 0;
    }

    public static int getPhase() {
        return phase;
    }

    public static boolean shouldOverrideCamera() {
        return phase == 1 || phase == 2 || phase == 3;
    }

    public static void updateCameraSmooth() {
        long now = System.nanoTime();
        float dt = (now - lastNanos) / 1_000_000_000.0f;
        lastNanos = now;
        if (dt < 0.0f) dt = 0.0f;
        if (dt > 0.05f) dt = 0.05f;

        float k = 1.0f - (float) Math.exp(-dt * 6.5f);
        smoothOrbitYaw += (targetOrbitYaw - smoothOrbitYaw) * k;
        smoothOrbitPitch += (targetOrbitPitch - smoothOrbitPitch) * k;
        smoothDist += (targetDist - smoothDist) * k;

        double radYaw = Math.toRadians(smoothOrbitYaw);
        double radPitch = Math.toRadians(smoothOrbitPitch);
        double horiz = Math.cos(radPitch) * smoothDist;
        double vert = Math.sin(radPitch) * smoothDist;

        double offsetX = Math.sin(radYaw) * horiz;
        double offsetZ = -Math.cos(radYaw) * horiz;

        // Slightly shift lookAt away from the left tuning panel so the car frames cleanly on the right
        double rx = -dirZ;
        double rz = dirX;
        double shift = (phase == 2) ? -0.45 : 0.0;
        Vec3d desiredLook = new Vec3d(spotX + rx * shift, spotY + 0.72, spotZ + rz * shift);
        Vec3d desiredPos = new Vec3d(spotX + offsetX, spotY + 0.78 + vert, spotZ + offsetZ);

        if (currentCamPos == null || currentLookAt == null) {
            currentCamPos = desiredPos;
            currentLookAt = desiredLook;
        } else {
            float ck = 1.0f - (float) Math.exp(-dt * 8.0f);
            currentCamPos = new Vec3d(
                    currentCamPos.x + (desiredPos.x - currentCamPos.x) * ck,
                    currentCamPos.y + (desiredPos.y - currentCamPos.y) * ck,
                    currentCamPos.z + (desiredPos.z - currentCamPos.z) * ck
            );
            currentLookAt = new Vec3d(
                    currentLookAt.x + (desiredLook.x - currentLookAt.x) * ck,
                    currentLookAt.y + (desiredLook.y - currentLookAt.y) * ck,
                    currentLookAt.z + (desiredLook.z - currentLookAt.z) * ck
            );
        }
    }

    public static Vec3d getCameraPos() {
        updateCameraSmooth();
        return currentCamPos;
    }

    public static Vec3d getCameraLookAt() {
        return currentLookAt != null ? currentLookAt : new Vec3d(spotX, spotY + 0.72, spotZ);
    }

    public static float getCameraYaw(Vec3d camPos, Vec3d target) {
        double dx = target.x - camPos.x;
        double dz = target.z - camPos.z;
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    public static float getCameraPitch(Vec3d camPos, Vec3d target) {
        double dx = target.x - camPos.x;
        double dy = target.y - camPos.y;
        double dz = target.z - camPos.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        return (float) -Math.toDegrees(Math.atan2(dy, Math.max(0.0001, horiz)));
    }

    public static void sendPreview(FullCarTuning tuning) {
        try {
            ClientPlayNetworking.send(new GarageNetwork.GaragePreviewConfigPayload(tuning.normalized()));
        } catch (Throwable ignored) {
        }
    }

    public static void sendSaveAndExit(FullCarTuning tuning) {
        FullCarTuning safe = tuning.normalized();
        RaceLobbyData.setLocalCarConfig(safe.primaryColor(), safe.secondaryColor(), safe.emblemId());
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.player != null) {
            RaceTrackManager.setPlayerCarConfig(client.player.getUuid(),
                    safe.primaryColor(), safe.secondaryColor(), safe.emblemId());
        }
        try {
            ClientPlayNetworking.send(new GarageNetwork.GarageSaveAndExitPayload(safe));
        } catch (Throwable ignored) {
        }
    }

    public static void sendCancelExit() {
        try {
            ClientPlayNetworking.send(GarageNetwork.GarageCancelExitPayload.INSTANCE);
        } catch (Throwable ignored) {
        }
    }
}
