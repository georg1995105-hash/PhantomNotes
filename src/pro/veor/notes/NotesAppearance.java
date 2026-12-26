package pro.veor.notes;

import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import static pro.veor.notes.SpaceUiCatalog.*;

enum NotesAppearance {
    TITANIUM(0, "Titanium Frost", "Titanium",
            0xff13202c, 0xfff2f7fc, 0xffb1c2d1, 0xffb4d7ed, 0xff152632,
            0xff354858, 0xff43596a, 0xfff3f8fc, 0xffbdceda, 0xff526879,
            0xff354858, 0xffeef5fa, 0xffb1c4d2, 0xff263b4b, 0xff455c6e,
            0xff223442, 0xff466378, 0xfff5fbff, 15, 20, 15, 57, 7,
            0xffa6d9f6, 0xffd2c4fa, 0xffa0dfc0, 0xfff5c69b, 0xffefb2a9,
            0xffb7d1fd, 0xff8eddd9, 0xffc2d7ec, 0xffeeb7d5, 0xffb4ced9),
    AURORA(6, "Aurora Glass", "Aurora",
            0xff151c2d, 0xfff5f6ff, 0xffbdc7da, 0xffb8e4ed, 0xff172c3b,
            0xff31394e, 0xff424d66, 0xfff5f8ff, 0xffbfcae0, 0xff535e76,
            0xff2c3b50, 0xfff0f7ff, 0xffb2c4df, 0xff28374b, 0xff4e6178,
            0xff30394e, 0xffc6e5f2, 0xff24374a, 23, 30, 28, 62, 9,
            0xffade6ff, 0xffe4caff, 0xff94ebcf, 0xffffd0ad, 0xffffc2cb,
            0xffbdd2ff, 0xffa2e8e0, 0xffc9dcf6, 0xfff8bfdf, 0xffb8ccdf),
    VOLT(2, "Volt Studio", "Volt",
            0xff14191c, 0xfff4f7f3, 0xffaebdb6, 0xffc5ed97, 0xff223219,
            0xff263432, 0xff35473b, 0xfff1f7f1, 0xffb6c9bf, 0xff40594b,
            0xff253331, 0xfff2f7ef, 0xffadbbb1, 0xff26322d, 0xff475b50,
            0xff26332c, 0xffc5ed97, 0xff253619, 15, 13, 12, 57, 7,
            0xffadd8eb, 0xffd6c6f7, 0xfface4ac, 0xffe8c793, 0xfff4b2a4,
            0xffb3c9f0, 0xff8cdbd1, 0xffbed4e0, 0xffeab7d7, 0xffbccfbe),
    NEXUS(1, "Nexus Fluid", "Nexus",
            0xff121929, 0xfff4f6ff, 0xffaebcdb, 0xffb5c5ff, 0xff202b4a,
            0xff303d57, 0xff3b4e70, 0xfff2f6ff, 0xffc0cde4, 0xff4c5d7b,
            0xff30405b, 0xfff2f6ff, 0xffb4c1d9, 0xff26344e, 0xff526580,
            0xff25334d, 0xff50648c, 0xfff6f8ff, 19, 28, 21, 63, 9,
            0xff9fd7ff, 0xffd3bcff, 0xff9fe0c6, 0xffffd0a3, 0xffffb6b1,
            0xffb7ceff, 0xff9fe5e0, 0xffc4d6f5, 0xfff2bade, 0xffb5c9e6),
    OCEAN(3, "Deep Ocean", "Ocean",
            0xff071b27, 0xffeefaff, 0xff95beca, 0xff79e0de, 0xff073036,
            0xff153b48, 0xff1d5160, 0xffeaffff, 0xffa2c9d2, 0xff2c5964,
            0xff153b48, 0xffe9faff, 0xff9ec5cd, 0xff102e3d, 0xff356172,
            0xff123140, 0xff275f6d, 0xffaeffed, 13, 20, 15, 57, 7,
            0xff9dd6f0, 0xffc5b7f9, 0xff94e4bc, 0xfff5c08b, 0xfff0a8a2,
            0xffa5c9f7, 0xff7ce6dd, 0xffaccced, 0xfff1b1d1, 0xffb0d1db);

    final int id;
    final String name, style;
    final int base, text, muted, accent, accentInk;
    final int note, pinned, noteText, noteMuted, stroke;
    final int tile, tileText, tileMuted, controls, controlBorder;
    final int dock, selected, selectedInk;
    final int round, dockRound, actionRound, noteHeight, noteGap;
    private final int[] categoryColors;

    NotesAppearance(int id, String name, String style,
                    int base, int text, int muted, int accent, int accentInk,
                    int note, int pinned, int noteText, int noteMuted, int stroke,
                    int tile, int tileText, int tileMuted, int controls, int controlBorder,
                    int dock, int selected, int selectedInk,
                    int round, int dockRound, int actionRound, int noteHeight, int noteGap,
                    int... categoryColors) {
        this.id=id; this.name=name; this.style=style;
        this.base=base; this.text=text; this.muted=muted; this.accent=accent; this.accentInk=accentInk;
        this.note=note; this.pinned=pinned; this.noteText=noteText; this.noteMuted=noteMuted; this.stroke=stroke;
        this.tile=tile; this.tileText=tileText; this.tileMuted=tileMuted;
        this.controls=controls; this.controlBorder=controlBorder;
        this.dock=dock; this.selected=selected; this.selectedInk=selectedInk;
        this.round=round; this.dockRound=dockRound; this.actionRound=actionRound;
        this.noteHeight=noteHeight; this.noteGap=noteGap;
        this.categoryColors=categoryColors;
    }

    static NotesAppearance fromId(int id) {
        for (NotesAppearance theme : values()) if (theme.id==id) return theme;
        // The retired system/light IDs (4 and 5) still resolve to Nexus.
        return NEXUS;
    }

    static NotesAppearance get(Context context) {
        return fromId(context.getSharedPreferences("settings",Context.MODE_PRIVATE).getInt("theme",2));
    }

    int[] palette() {
        return new int[]{base,controls,accent,text,muted,controlBorder,Emerald.mix(controls,accent,.13f)};
    }

    int categoryColor(int category) {
        for (int i=0;i<TYPES.length;i++) if (TYPES[i]==category) return categoryColors[i];
        return accent;
    }

    int[] swatches() {
        int sampleBase=this==AURORA?0xff25263e:base;
        int sampleCard=this==AURORA?0xff42475e:this==VOLT?pinned:this==NEXUS?0xff303e5a:note;
        return new int[]{sampleBase,sampleCard,accent,text};
    }

    GradientDrawable shape(Activity activity, int color, int radius, int edge) {
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(Emerald.dp(activity,radius));
        if (edge!=0) shape.setStroke(Emerald.dp(activity,1),edge);
        return shape;
    }

    private GradientDrawable gradient(Activity activity, int top, int bottom, int radius, int edge) {
        GradientDrawable shape=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{top,bottom});
        shape.setCornerRadius(Emerald.dp(activity,radius));
        shape.setDither(true);
        if (edge!=0) shape.setStroke(Emerald.dp(activity,1),edge);
        return shape;
    }

    GradientDrawable control(Activity activity, boolean active, int radius) {
        if (!active) return material(activity,controls,radius,controlBorder);
        return Emerald.fluid(activity)?(android.graphics.Color.luminance(selectedInk)<.25f?lit(activity,selected,radius):glass(activity,selected,radius,0)):shape(activity,selected,radius,0);
    }

    GradientDrawable action(Activity activity, int fallbackRadius) {
        if (Emerald.fluid(activity)) return lit(activity,accent,fallbackRadius);
        if (this==AURORA)
            return gradient(activity,0xffd9c6fb,0xffa9e3e5,fallbackRadius,0);
        return shape(activity,accent,fallbackRadius,0);
    }

    GradientDrawable selectedSegment(Activity activity, int radius) {
        if (Emerald.fluid(activity)) return android.graphics.Color.luminance(segmentInk())<.25f?lit(activity,selected,radius):glass(activity,selected,radius,0);
        if (this==AURORA) return gradient(activity,0xffc7b9f4,0xffb1e6eb,radius,0);
        return shape(activity,selected,radius,this==TITANIUM?0xff6f8998:0);
    }

    int segmentInk() {
        return this==AURORA?0xff26354b:selectedInk;
    }

    // Keep the glass specular highlight readable against this theme's weakest ink.
    private int glassTop(int fill) {
        return limitDark(Emerald.mix(fill,accent,.37f));
    }

    private int limitDark(int target) {
        float min=android.graphics.Color.luminance(muted);
        min=Math.min(min,Math.min(android.graphics.Color.luminance(noteMuted),android.graphics.Color.luminance(tileMuted)));
        for(int ink:categoryColors) min=Math.min(min,android.graphics.Color.luminance(ink));
        float max=(min+.05f)/4.55f-.05f;
        while(android.graphics.Color.luminance(target)>max) target=Emerald.mix(target,0xff000000,.045f);
        return target;
    }

    GradientDrawable material(Activity activity,int fill,int radius,int edge) {
        return Emerald.fluid(activity)?glass(activity,fill,radius,edge):shape(activity,fill,radius,edge);
    }

    // Buttons with dark text retain a light surface at both ends.
    private GradientDrawable lit(Activity activity,int fill,int radius) {
        return gradient(activity,Emerald.mix(fill,0xffffffff,.36f),Emerald.mix(fill,accent,.55f),radius,0);
    }

    private GradientDrawable glass(Activity activity, int fill, int radius, int edge) {
        float corner=Emerald.dp(activity,radius);
        float highlight=Emerald.dp(activity,1);
        int[] stops={glassTop(fill),Emerald.mix(fill,base,.28f),Emerald.mix(base,0xff000000,.55f)};
        GradientDrawable shape=new GradientDrawable(GradientDrawable.Orientation.TL_BR,stops) {
            private final Paint sheen=new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF rect=new RectF();
            @Override public void draw(Canvas canvas) {
                super.draw(canvas);
                rect.set(getBounds());
                rect.inset(1.5f*highlight,1.5f*highlight);
                if (rect.isEmpty()) return;
                int save=canvas.save();
                canvas.clipRect(rect.left,rect.top-highlight,rect.right,rect.top+2*highlight);
                sheen.setColor(0xeefaff);
                sheen.setAlpha(Math.round(getAlpha()*.38f));
                sheen.setStyle(Paint.Style.STROKE);
                sheen.setStrokeWidth(highlight);
                canvas.drawRoundRect(rect,corner,corner,sheen);
                canvas.restoreToCount(save);
            }
        };
        shape.setCornerRadius(corner);
        shape.setDither(true);
        shape.setStroke(Emerald.dp(activity,1),Emerald.mix(edge==0?fill:edge,accent,.42f));
        return shape;
    }

    GradientDrawable tile(Activity activity) {
        return Emerald.fluid(activity)?glass(activity,tile,22,stroke):shape(activity,tile,19,stroke);
    }

    Drawable note(Activity activity, boolean important, boolean checked) {
        boolean fluid=Emerald.fluid(activity);
        int radius=this==NEXUS?23:round+(fluid&&!important?4:0);
        int edge=this==OCEAN&&important?0xff5b9eaa:stroke;
        if (this==VOLT) edge=0;
        GradientDrawable card;
        if (checked) card=material(activity,Emerald.mix(controls,accent,.13f),radius,accent);
        else if (!important) card=fluid?glass(activity,note,radius,edge):shape(activity,note,radius,edge);
        else if (fluid) card=glass(activity,pinned,radius,edge);
        else if (this==AURORA) card=gradient(activity,0xff4c4967,0xff365967,radius,edge);
        else card=shape(activity,pinned,radius,edge);
        int stripe=this==VOLT?(important?accent:0xff55755c):this==TITANIUM&&important?0xffbcdef5:0;
        if (checked||stripe==0) return card;
        // Clip the leading accent to the rounded shape, including RTL layouts.
        return new android.graphics.drawable.LayerDrawable(new Drawable[]{card,
            new android.graphics.drawable.ShapeDrawable() {
                private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
                private final Path clip=new Path();
                private final RectF rect=new RectF();
                @Override public void draw(Canvas canvas) {
                    rect.set(getBounds());
                    clip.rewind();
                    int corner=Emerald.dp(activity,radius);
                    clip.addRoundRect(rect,corner,corner,Path.Direction.CW);
                    int save=canvas.save();
                    canvas.clipPath(clip);
                    paint.setColor(stripe);
                    float width=Emerald.dp(activity,important?3:2);
                    if (getLayoutDirection()==android.view.View.LAYOUT_DIRECTION_RTL)
                        canvas.drawRect(rect.right-width,rect.top,rect.right,rect.bottom,paint);
                    else canvas.drawRect(rect.left,rect.top,rect.left+width,rect.bottom,paint);
                    canvas.restoreToCount(save);
                }
            }});
    }

    int statusColor() {
        if (this==AURORA) return 0xff393558;
        if (this==OCEAN) return 0xff102936;
        return base;
    }

    int backdropTop(Activity activity) {
        return Emerald.fluid(activity)?limitDark(Emerald.mix(statusColor(),accent,.20f)):statusColor();
    }

    Drawable backdrop(Activity activity) {
        if (Emerald.fluid(activity)) {
            GradientDrawable field=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{backdropTop(activity),Emerald.mix(base,accent,.075f),Emerald.mix(base,0xff000000,.35f)});
            field.setDither(true);
            return field;
        }
        if (this==OCEAN) {
            GradientDrawable ocean=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xff102936,0xff0c222f,base,base});
            ocean.setDither(true);
            return ocean;
        }
        if (this==TITANIUM||this==VOLT) return shape(activity,base,0,0);
        return new android.graphics.drawable.LayerDrawable(this==AURORA
                ? new Drawable[]{shape(activity,base,0,0),
                    new Glow(1f,.8f,.70f,0xff16404a),new Glow(.12f,.02f,.58f,0xff393558)}
                : new Drawable[]{shape(activity,base,0,0),new Glow(.98f,0,.58f,0xff2b375a)});
    }

    private static final class Glow extends Drawable {
        private final float x,y,radius;
        private final int color;
        private final Paint paint=new Paint(Paint.DITHER_FLAG);

        Glow(float x, float y, float radius, int color) {
            this.x=x;this.y=y;this.radius=radius;this.color=color;
        }

        @Override protected void onBoundsChange(Rect bounds) {
            float width=Math.max(1,bounds.width()),height=Math.max(1,bounds.height());
            RadialGradient glow=new RadialGradient(0,0,radius,color,color&0x00ffffff,Shader.TileMode.CLAMP);
            Matrix scale=new Matrix();
            // The CSS ellipse reaches the farthest corner before its fade percentage.
            float corner=1.41421356f;
            scale.setScale(corner*Math.max(x,1f-x)*width,corner*Math.max(y,1f-y)*height);
            scale.postTranslate(bounds.left+x*width,bounds.top+y*height);
            glow.setLocalMatrix(scale);
            paint.setShader(glow);
        }

        @Override public void draw(Canvas canvas) {canvas.drawRect(getBounds(),paint);}
        @Override public void setAlpha(int alpha) {paint.setAlpha(alpha);invalidateSelf();}
        @Override public void setColorFilter(ColorFilter filter) {paint.setColorFilter(filter);invalidateSelf();}
        @Override public int getOpacity() {return PixelFormat.TRANSLUCENT;}
    }
}
