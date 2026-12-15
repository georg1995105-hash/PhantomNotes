package pro.veor.notes;

/** Does not start OCR or access user documents. */
public final class SpaceTextTest {
    public static void main(String[] args) {
        int[] box={20,30,120,54};
        assert SpaceText.hit(box,20,30,99);
        assert SpaceText.hit(box,119.9f,53.99f,85);
        assert !SpaceText.hit(box,120,45,95);
        assert !SpaceText.hit(box,19,45,95);
        assert !SpaceText.hit(box,40,54,95);
        assert !SpaceText.hit(box,40,29,95);
        assert !SpaceText.hit(box,60,45,32);
        assert !SpaceText.hit(null,60,45,90);
        assert !SpaceText.hit(new int[]{10,20},60,45,90);
        assert !SpaceText.hit(box,Float.NaN,45,99);
        assert !SpaceText.contrast(new int[]{0xff303030,0xff343434,0xff323232});
        assert SpaceText.contrast(new int[]{0xffffffff,0xff000000});
        assert SpaceText.contrast(new int[]{0xff000000,0xffffffff});
        // A 400x250 tile, displaced and scaled in the displayed base. All eight EXIF cases.
        float[][] cases={{1,0,0,1,80,40},{-1,0,0,1,320,40},{-1,0,0,-1,320,210},
                {1,0,0,-1,80,210},{0,1,1,0,40,80},{0,-1,1,0,210,80},
                {0,-1,-1,0,210,320},{0,1,-1,0,40,320}};
        for(float[] t:cases){
            float[] o=SpaceText.orientation(new float[]{t[0]*.2f,t[1]*.2f,17,t[2]*.3f,t[3]*.3f,98,0,0,1},400,250);
            assert o!=null;
            assert o[0]*80+o[1]*40+o[2]==t[4];
            assert o[3]*80+o[4]*40+o[5]==t[5];
        }
        assert SpaceText.orientation(new float[9],10,10)==null;
        System.out.println("Space word tap: bounds, confidence, light/dark and empty regions passed");
    }
}
