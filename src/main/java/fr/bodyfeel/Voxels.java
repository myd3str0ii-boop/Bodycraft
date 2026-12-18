package fr.bodyfeel;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;

/**
 * Copie des blocs pleins autour du joueur, sous forme de texture, pour que le shader de la lampe puisse
 * lancer ses rayons dans le vrai décor sans rien lire de l'image du shaderpack.
 *
 * La grille fait 48x48x48 blocs, stockée « en tore » : l'index d'un bloc est ses coordonnées modulo 48.
 * Quand le joueur bouge, rien n'est décalé : chaque image rafraîchit quelques plans autour de lui,
 * et un cycle complet prend une dizaine d'images (de quoi suivre les déplacements et les blocs cassés).
 */
final class Voxels {
    static final int G = 48;          // côté de la grille
    static final int HALF = G / 2;
    static final int COLS = 7;        // les 48 tranches en Z sont rangées sur 7 colonnes
    static final int TEX = G * COLS;  // 336 x 336
    private static final int PLANES_PER_FRAME = 4;

    static int texture;
    static int baseX, baseY, baseZ;   // bloc de la caméra

    private static final byte[] data = new byte[TEX * TEX];
    private static final ByteBuffer upload = BufferUtils.createByteBuffer(TEX * TEX);
    private static int plane;

    /** Lecture des blocs (processeur uniquement : aucun appel OpenGL ici, car on est au milieu du rendu du shaderpack). */
    static void scan(Level level, Vec3 cam) {
        baseX = Mth.floor(cam.x);
        baseY = Mth.floor(cam.y);
        baseZ = Mth.floor(cam.z);
        int x0 = baseX - HALF, y0 = baseY - HALF, z0 = baseZ - HALF;
        int minY = level.getMinBuildHeight(), maxY = level.getMaxBuildHeight();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int n = 0; n < PLANES_PER_FRAME; n++) {
            int xi = plane;
            plane = (plane + 1) % G;
            int wx = x0 + Math.floorMod(xi - x0, G);
            for (int zi = 0; zi < G; zi++) {
                int wz = z0 + Math.floorMod(zi - z0, G);
                int rowBase = (zi / COLS) * G;
                int colBase = (zi % COLS) * G;
                for (int yi = 0; yi < G; yi++) {
                    int wy = y0 + Math.floorMod(yi - y0, G);
                    boolean solid = false;
                    if (wy >= minY && wy < maxY) {
                        pos.set(wx, wy, wz);
                        BlockState state = level.getBlockState(pos);
                        solid = !state.isAir() && state.isCollisionShapeFullBlock(level, pos);
                    }
                    data[(rowBase + yi) * TEX + colBase + xi] = (byte) (solid ? 255 : 0);
                }
            }
        }

    }

    /** Envoi de la grille au GPU, au moment du dessin de la lampe (état OpenGL vanilla). */
    static void upload() {
        ensureTexture();
        upload.clear();
        upload.put(data);
        upload.flip();
        GlStateManager._bindTexture(texture);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, TEX, TEX, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, upload);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GlStateManager._bindTexture(0);
    }

    private static void ensureTexture() {
        if (texture != 0) return;
        texture = GL11.glGenTextures();
        GlStateManager._bindTexture(texture);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8, TEX, TEX, 0, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GlStateManager._bindTexture(0);
    }
}
