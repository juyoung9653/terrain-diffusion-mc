package com.github.xandergos.terraindiffusionmc.client.horizon;

/** Build the complete immutable upload on the worker. Positions stay local even near the world border. */
final class HorizonTriangles {
    static final boolean TRACE = Boolean.getBoolean("td.realism.horizon.trace");
    record BuildingBatch(int count, int x, int y, int z) {}
    final BuildingBatch buildings;
    final int[] vertices;
    final int x, y, z;
    private int count;

    HorizonTriangles(HorizonMesh mesh) {
        x = mesh.x;
        y = mesh.y;
        z = mesh.z;
        int triangles = mesh.cells().size() * 2;
        int buildingsInBatch = 0;
        HorizonMesh.Shape first = null;
        for (var shape : mesh.shapes()) {
            triangles += shape.tree() ? 10 : 14;
            if (TRACE && !shape.tree()) {
                if (first == null) first = shape;
                buildingsInBatch++;
            }
        }
        buildings = first == null ? null : new BuildingBatch(buildingsInBatch, first.x(), first.y(), first.z());
        vertices = new int[triangles * 3 * 4];
        for (var cell : mesh.cells()) {
            int x0 = cell.x(), x1 = x0 + cell.size(), z0 = cell.z(), z1 = z0 + cell.size(), color = cell.color();
            put(x0, cell.nw(), z0, color); put(x0, cell.sw(), z1, color); put(x1, cell.se(), z1, color);
            put(x0, cell.nw(), z0, color); put(x1, cell.se(), z1, color); put(x1, cell.ne(), z0, color);
        }
        for (var shape : mesh.shapes()) {
            int cx = shape.x(), cz = shape.z(), h = shape.y() + shape.height();
            int x0 = cx - shape.width()/2, z0 = cz - shape.depth()/2;
            int x1 = x0 + shape.width(), z1 = z0 + shape.depth();
            int color = shape.color(), base = shape.y()-2;
            if (shape.tree()) {
                // A stand of trees, with narrower crowns in cold forest.
                int top = color == 0xff3c5548 ? 1 : Math.max(2, shape.width()/4);
                sides(x0, x1, z0, z1, base, cx-top, cx+top, cz-top, cz+top, h, color);
                cap(cx-top, cx+top, cz-top, cz+top, h, color);
            } else {
                int eave = h - Math.clamp(shape.height()/3, 2, 5);
                sides(x0, x1, z0, z1, base, x0, x1, z0, z1, eave, color);
                int roof = 0xff775547;
                put(x0,eave,z0,color); put(cx,h,z0,color); put(x1,eave,z0,color);
                put(x1,eave,z1,color); put(cx,h,z1,color); put(x0,eave,z1,color);
                wall(x0,z0,x0,z1,eave,cx,z0,cx,z1,h,roof);
                wall(x1,z1,x1,z0,eave,cx,z1,cx,z0,h,roof);
            }
        }
        if (count != vertices.length) throw new IllegalStateException("Incomplete horizon vertex batch");
    }

    private void sides(int a,int b,int c,int d,int bottom,int e,int f,int g,int h,int top,int color) {
        wall(a,c,b,c,bottom,e,g,f,g,top,color);
        wall(b,c,b,d,bottom,f,g,f,h,top,color);
        wall(b,d,a,d,bottom,f,h,e,h,top,color);
        wall(a,d,a,c,bottom,e,h,e,g,top,color);
    }

    private void cap(int a,int b,int c,int d,int height,int color) {
        put(a,height,c,color); put(a,height,d,color); put(b,height,d,color);
        put(a,height,c,color); put(b,height,d,color); put(b,height,c,color);
    }

    private void wall(int a,int b,int c,int d,int y0,int e,int f,int g,int h,int y1,int color) {
        put(a,y0,b,color); put(e,y1,f,color); put(g,y1,h,color);
        put(a,y0,b,color); put(g,y1,h,color); put(c,y0,d,color);
    }

    private void put(int px, int py, int pz, int color) {
        vertices[count++] = px - x;
        vertices[count++] = py - y;
        vertices[count++] = pz - z;
        vertices[count++] = color;
    }
}
