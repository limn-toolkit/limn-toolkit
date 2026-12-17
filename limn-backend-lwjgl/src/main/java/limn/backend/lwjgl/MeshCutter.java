package limn.backend.lwjgl;

import limn.math.Mat4;
import limn.render3d.VertexAttribute;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Draws meshes cut to the view, on Apple's software renderer, which loses triangles that reach past
 * it (see {@link GlBatch#cutsTriangles}): a floor or a wall the eye stands in was missing in part or
 * altogether from half the views of it. A mesh whose box is inside the view is drawn from its own
 * buffers; of any other, the triangles in the view and what is left of those that cross its edge are
 * worked out here at every draw, and sent with the vertices they use and no others.
 */
final class MeshCutter {

    private static final int FIRST_CAPACITY = 4096;

    private final Map<List<VertexAttribute>, Integer> vertexArrays = new HashMap<>();
    private int vbo;
    private int ebo;
    private FloatBuffer vertices;
    private IntBuffer indices;
    /** Per vertex of the mesh being cut: the sides it lies outside of, one bit each, and its place among the sent. */
    private byte[] outside = new byte[0];
    private int[] sentAs = new int[0];
    private int sent;

    /**
     * Draws a mesh under the program in use.
     *
     * @param viewProjection what takes the world to clip space
     * @param model          what takes the mesh to the world
     */
    void draw(GlMesh mesh, Mat4 viewProjection, Mat4 model) {
        FrustumCut cut = mesh.cut();
        cut.to(viewProjection, model, mesh.bounds());
        if (cut.holds(mesh.bounds())) {
            mesh.drawTriangles();
            return;
        }
        cut(mesh, cut);
        if (indices.position() == 0) {
            return; // none of it in the view
        }
        vertices.flip();
        indices.flip();
        Gl.glBindVertexArray(vertexArray(mesh));
        Gl.glBindBuffer(GL33C.GL_ARRAY_BUFFER, vbo);
        Gl.glBufferData(GL33C.GL_ARRAY_BUFFER, vertices, GL33C.GL_STREAM_DRAW);
        Gl.glBufferData(GL33C.GL_ELEMENT_ARRAY_BUFFER, indices, GL33C.GL_STREAM_DRAW);
        Gl.glDrawElements(GL33C.GL_TRIANGLES, indices.limit(), GL33C.GL_UNSIGNED_INT, 0L);
        Gl.glBindVertexArray(0);
        Gl.glBindBuffer(GL33C.GL_ARRAY_BUFFER, 0);
    }

    /** The vertex array over both buffers for the attributes the mesh has, made the first time. */
    private int vertexArray(GlMesh mesh) {
        Integer made = vertexArrays.get(mesh.layout());
        if (made != null) {
            return made;
        }
        if (vbo == 0) {
            vbo = Gl.glGenBuffers();
            ebo = Gl.glGenBuffers();
        }
        int vao = Gl.glGenVertexArrays();
        Gl.glBindVertexArray(vao);
        Gl.glBindBuffer(GL33C.GL_ARRAY_BUFFER, vbo);
        Gl.glBindBuffer(GL33C.GL_ELEMENT_ARRAY_BUFFER, ebo);
        GlMesh.attributes(mesh.layout(), mesh.stride());
        vertexArrays.put(List.copyOf(mesh.layout()), vao);
        return vao;
    }

    /** Fills the two buffers with what of the mesh is in the view, in the mesh's own order. */
    private void cut(GlMesh mesh, FrustumCut cut) {
        int stride = mesh.stride();
        int count = mesh.vertexCount();
        FloatBuffer from = mesh.vertices();
        float[] data = from.array();
        if (outside.length < count) {
            outside = new byte[count];
            sentAs = new int[count];
        }
        for (int v = 0; v < count; v++) {
            int bits = 0;
            for (int side = 0; side < FrustumCut.SIDES; side++) {
                if (!(cut.distance(data, v * stride, side) >= 0)) {
                    bits |= 1 << side;
                }
            }
            outside[v] = (byte) bits;
        }
        Arrays.fill(sentAs, 0, count, -1);
        sent = 0;
        if (vertices == null) {
            vertices = MemoryUtil.memAllocFloat(FIRST_CAPACITY);
            indices = MemoryUtil.memAllocInt(FIRST_CAPACITY);
        }
        vertices.clear();
        indices.clear();
        int[] triangles = mesh.indices();
        for (int i = 0; i + 2 < triangles.length; i += 3) {
            int a = triangles[i];
            int b = triangles[i + 1];
            int c = triangles[i + 2];
            if ((outside[a] & outside[b] & outside[c]) != 0) {
                continue; // all of it past one side
            }
            if (vertices.remaining() < FrustumCut.MAX_CORNERS * stride) {
                vertices = MemoryUtil.memRealloc(vertices,
                        Math.max(vertices.capacity() * 2, vertices.position() + FrustumCut.MAX_CORNERS * stride));
            }
            if (indices.remaining() < 3 * (FrustumCut.MAX_CORNERS - 2)) {
                indices = MemoryUtil.memRealloc(indices, indices.capacity() * 2);
            }
            int corners = (outside[a] | outside[b] | outside[c]) == 0 ? -1 : cut.cut(from, a, b, c);
            if (corners < 0) {
                indices.put(send(data, a, stride)).put(send(data, b, stride)).put(send(data, c, stride));
                continue;
            }
            for (int corner = 0; corner < corners; corner++) {
                cut.put(corner, vertices);
            }
            for (int corner = 2; corner < corners; corner++) {
                indices.put(sent).put(sent + corner - 1).put(sent + corner);
            }
            sent += corners;
        }
    }

    /** @return the place among the vertices sent of one of the mesh's, which is appended the first time */
    private int send(float[] data, int vertex, int stride) {
        if (sentAs[vertex] < 0) {
            vertices.put(data, vertex * stride, stride);
            sentAs[vertex] = sent++;
        }
        return sentAs[vertex];
    }

    /** Forgets the buffers without a GL call, the context they lived in being gone. */
    void contextLost() {
        vertexArrays.clear();
        vbo = 0;
        ebo = 0;
    }

    void dispose() {
        if (vbo != 0) {
            vertexArrays.values().forEach(Gl::glDeleteVertexArrays);
            Gl.glDeleteBuffers(vbo);
            Gl.glDeleteBuffers(ebo);
            contextLost();
        }
        MemoryUtil.memFree(vertices); // freeing null does nothing
        MemoryUtil.memFree(indices);
        vertices = null;
        indices = null;
    }
}
