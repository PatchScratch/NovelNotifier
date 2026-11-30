#!/usr/bin/env python3
"""Turn an Android vector drawable into the ImageVector code of NoCoverArt.kt.

Usage: vector_to_imagevector.py <drawable.xml> > NoCoverArt.kt

The output mirrors what Compose's own XML parser builds on Android
(VectorDrawable.toImageVector): the same path nodes, brushes, alphas, caps
and group transforms, so both platforms draw the same picture through the
same VectorPainter. Supports what the app's art uses: fill (colour + alpha),
stroke (colour, width, cap), and groups (pivot, scale, translate, rotation).
"""
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"


def a(el, name, default=None):
    return el.get(ANDROID + name, default)


def color(value):
    # A colour with no alpha channel is opaque, as Android reads it.
    argb = int(value.lstrip("#"), 16)
    return "Color(0x%08X)" % (argb if len(value.lstrip("#")) == 8 else 0xFF000000 | argb)


def emit_path(el, out, indent):
    parts = ['pathData = addPathNodes("%s")' % a(el, "pathData")]
    fill = a(el, "fillColor")
    stroke = a(el, "strokeColor")
    if fill is not None:
        parts.append("fill = SolidColor(%s)" % color(fill))
    alpha = a(el, "fillAlpha")
    if alpha is not None:
        parts.append("fillAlpha = %sf" % alpha)
    if stroke is not None:
        parts.append("stroke = SolidColor(%s)" % color(stroke))
        width = a(el, "strokeWidth")
        if width is not None:
            parts.append("strokeLineWidth = %sf" % width)
        cap = a(el, "strokeLineCap")
        if cap:
            parts.append("strokeLineCap = StrokeCap.%s" % cap.capitalize())
    pad = "    " * indent
    out.append(pad + "addPath(")
    for i, p in enumerate(parts):
        out.append(pad + "    " + p + ("," if i < len(parts) - 1 else ""))
    out.append(pad + ")")


def emit_group(el, out, indent, name):
    args = ['name = "%s"' % name]
    for attr, param in (("rotation", "rotate"), ("pivotX", "pivotX"), ("pivotY", "pivotY"),
                        ("scaleX", "scaleX"), ("scaleY", "scaleY"),
                        ("translateX", "translationX"), ("translateY", "translationY")):
        v = a(el, attr)
        if v is not None and float(v) != (1.0 if attr.startswith("scale") else 0.0):
            args.append("%s = %sf" % (param, v))
    pad = "    " * indent
    out.append(pad + "group(")
    for i, p in enumerate(args):
        out.append(pad + "    " + p + ("," if i < len(args) - 1 else ""))
    out.append(pad + ") {")
    children(el, out, indent + 1, name)
    out.append(pad + "}")


def children(el, out, indent, prefix):
    n = 0
    for child in el:
        if child.tag == "path":
            emit_path(child, out, indent)
        elif child.tag == "group":
            n += 1
            emit_group(child, out, indent, "%s%d" % (prefix, n))


def main():
    root = ET.parse(sys.argv[1]).getroot()
    assert root.tag == "vector", root.tag
    w, h = a(root, "width"), a(root, "height")
    vw, vh = float(a(root, "viewportWidth")), float(a(root, "viewportHeight"))
    out = []
    out.append("        ImageVector.Builder(")
    out.append('            name = "ic_shiba_no_cover",')
    out.append("            defaultWidth = %s.dp," % w.rstrip("dp"))
    out.append("            defaultHeight = %s.dp," % h.rstrip("dp"))
    out.append("            viewportWidth = %sf," % vw)
    out.append("            viewportHeight = %sf" % vh)
    out.append("        ).apply {")
    children(root, out, 3, "g")
    out.append("        }.build()")
    print("\n".join(out))


if __name__ == "__main__":
    main()
