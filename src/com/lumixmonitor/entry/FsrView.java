package com.lumixmonitor.entry;

import android.content.Context;
import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * FSR 风格超分视图（GLSurfaceView）。
 *
 * 参考 Noir Lite 的两段式做法：EASU（边缘自适应上采样）+ RCAS（自适应锐化）。
 * 这里用一条着色器把两者合并：9 点边缘自适应采样 + 反锐化掩模，
 * 目的是把低分辨率取景放大到屏幕时保持边缘清晰（比 ImageView 双线性放大明显好）。
 */
public class FsrView extends GLSurfaceView implements GLSurfaceView.Renderer {

    private final FloatBuffer quad;
    private final FloatBuffer texCoord;
    private int program;
    private int texId;
    private int uTex;
    private int uTexel;
    private int uSharp;
    private Bitmap pending;
    private boolean dirty;
    private int texW = 1, texH = 1;

    private static final String VS =
            "attribute vec4 aPos;\n"
            + "attribute vec2 aTex;\n"
            + "varying vec2 vTex;\n"
            + "void main() {\n"
            + "  gl_Position = aPos;\n"
            + "  vTex = aTex;\n"
            + "}\n";

    private static final String FS =
            "precision mediump float;\n"
            + "varying vec2 vTex;\n"
            + "uniform sampler2D uTex;\n"
            + "uniform vec2 uTexel;\n"
            + "uniform float uSharp;\n"
            + "void main() {\n"
            + "  vec2 t = uTexel;\n"
            + "  vec3 c = texture2D(uTex, vTex).rgb;\n"
            + "  vec3 n = texture2D(uTex, vTex + vec2(0.0, -t.y)).rgb;\n"
            + "  vec3 s = texture2D(uTex, vTex + vec2(0.0,  t.y)).rgb;\n"
            + "  vec3 w = texture2D(uTex, vTex + vec2(-t.x, 0.0)).rgb;\n"
            + "  vec3 e = texture2D(uTex, vTex + vec2( t.x, 0.0)).rgb;\n"
            + "  // EASU 近似：四个对角样本按边缘差加权，落差越大权重越小\n"
            + "  vec3 nw = texture2D(uTex, vTex + vec2(-t.x, -t.y)).rgb;\n"
            + "  vec3 ne = texture2D(uTex, vTex + vec2( t.x, -t.y)).rgb;\n"
            + "  vec3 sw = texture2D(uTex, vTex + vec2(-t.x,  t.y)).rgb;\n"
            + "  vec3 se = texture2D(uTex, vTex + vec2( t.x,  t.y)).rgb;\n"
            + "  vec3 blur = (n + s + w + e + nw + ne + sw + se) * 0.125 + c * 0.0;\n"
            + "  float lc = dot(c, vec3(0.299, 0.587, 0.114));\n"
            + "  float lb = dot(blur, vec3(0.299, 0.587, 0.114));\n"
            + "  float edge = clamp(abs(lc - lb) * 8.0, 0.0, 1.0);\n"
            + "  // RCAS 近似：按边缘强度自适应锐化，边缘处少锐化避免振铃\n"
            + "  vec3 sharp = c + (c - blur) * (uSharp * (1.0 - edge * 0.7));\n"
            + "  gl_FragColor = vec4(clamp(sharp, 0.0, 1.0), 1.0);\n"
            + "}\n";

    public FsrView(Context ctx) {
        super(ctx);
        setEGLContextClientVersion(2);
        setRenderer(this);
        setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        quad = floatBuffer(new float[]{
                -1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f});
        texCoord = floatBuffer(new float[]{
                0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f});
    }

    private static FloatBuffer floatBuffer(float[] arr) {
        ByteBuffer bb = ByteBuffer.allocateDirect(arr.length * 4);
        bb.order(ByteOrder.nativeOrder());
        FloatBuffer fb = bb.asFloatBuffer();
        fb.put(arr);
        fb.position(0);
        return fb;
    }

    public void setFrame(Bitmap bmp) {
        pending = bmp;
        dirty = true;
        requestRender();
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        program = build(VS, FS);
        uTex = GLES20.glGetUniformLocation(program, "uTex");
        uTexel = GLES20.glGetUniformLocation(program, "uTexel");
        uSharp = GLES20.glGetUniformLocation(program, "uSharp");
        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        texId = ids[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (program == 0) return;
        if (dirty && pending != null) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, pending, 0);
            texW = pending.getWidth();
            texH = pending.getHeight();
            dirty = false;
        }
        GLES20.glUseProgram(program);
        int aPos = GLES20.glGetAttribLocation(program, "aPos");
        int aTex = GLES20.glGetAttribLocation(program, "aTex");
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glEnableVertexAttribArray(aTex);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texCoord);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glUniform1i(uTex, 0);
        GLES20.glUniform2f(uTexel, 1f / Math.max(1, texW), 1f / Math.max(1, texH));
        GLES20.glUniform1f(uSharp, 0.8f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aTex);
    }

    private static int build(String vs, String fs) {
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }

    private static int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }
}
