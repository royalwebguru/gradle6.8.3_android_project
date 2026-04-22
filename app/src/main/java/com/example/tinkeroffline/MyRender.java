package com.example.tinkeroffline;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.MotionEvent;

import org.rajawali3d.renderer.Renderer;
import org.rajawali3d.primitives.Sphere;
import org.rajawali3d.materials.Material;
import org.rajawali3d.materials.textures.Texture;

import java.io.IOException;
import java.io.InputStream;

class MyRenderer extends Renderer {

    private float rotX = 0;
    private float rotY = 0;
    private float currentFov = 75f;

    public MyRenderer(Context context) {
        super(context);
    }

    @Override
    protected void initScene() {
        Sphere sphere = new Sphere(50, 64, 64);
        sphere.setScaleX(-1);

        Material material = new Material();
        material.setColorInfluence(0);

        try {
            InputStream is = getContext().getAssets().open("panorama.jpg");
            Bitmap bitmap = BitmapFactory.decodeStream(is);

            Texture texture = new Texture("pano", bitmap);
            material.addTexture(texture);

        } catch (Exception e) {
            e.printStackTrace();
        }

        sphere.setMaterial(material);
        getCurrentScene().addChild(sphere);

        getCurrentCamera().setPosition(0, 0, 0);
    }

    @Override
    public void onOffsetsChanged(float xOffset, float yOffset,
                                 float xOffsetStep, float yOffsetStep,
                                 int xPixelOffset, int yPixelOffset) {
        // Not used
    }

    @Override
    public void onTouchEvent(MotionEvent event) {
        // Optional
    }

    public void rotate(float dx, float dy) {
        rotX += dx;
        rotY += dy;

        getCurrentCamera().setRotation(rotY, rotX, 0);
    }

    public void updatePanorama(Bitmap bitmap) {
        try {
            Material material = new Material();
            material.setColorInfluence(0);

            Texture texture = new Texture("pano", bitmap);

            material.addTexture(texture);

            getCurrentScene().getChildrenCopy().get(0).setMaterial(material);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void zoom(float delta) {
        currentFov += delta;

        // Limit zoom range (IMPORTANT)
        if (currentFov < 30f) currentFov = 30f;   // max zoom in
        if (currentFov > 100f) currentFov = 100f; // max zoom out

        getCurrentCamera().setFieldOfView(currentFov);
    }
}