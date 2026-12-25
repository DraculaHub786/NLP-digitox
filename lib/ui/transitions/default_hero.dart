
import 'dart:ui';

import 'package:flutter/material.dart';

class DefaultHero extends StatelessWidget {
  const DefaultHero({
    super.key,
    required this.tag,
    required this.child,
  });

  final Object tag;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    return Hero(
      createRectTween: (begin, end) => _DefaultRectTween(begin, end),
      // Keep the flying child laid out at its natural size inside a FittedBox
      // so intermediate (shrinking) flight rects during dialog open/close and
      // simultaneous theme/color/locale rebuilds can never trigger transient
      // sub-pixel or multi-pixel RenderFlex overflow warnings.
      flightShuttleBuilder: (
        flightContext,
        animation,
        flightDirection,
        fromHeroContext,
        toHeroContext,
      ) {
        final targetContext = flightDirection == HeroFlightDirection.push
            ? toHeroContext
            : fromHeroContext;
        final targetHero = targetContext.widget as Hero;
        final renderObj = targetContext.findRenderObject();
        final targetSize = renderObj is RenderBox && renderObj.hasSize
            ? renderObj.size
            : null;

        final content = targetSize != null && !targetSize.isEmpty
            ? SizedBox(
                width: targetSize.width,
                height: targetSize.height,
                child: targetHero.child,
              )
            : targetHero.child;

        return Material(
          type: MaterialType.transparency,
          child: ClipRect(
            child: FittedBox(
              fit: BoxFit.contain,
              alignment: Alignment.center,
              child: content,
            ),
          ),
        );
      },
      tag: tag,
      child: Material(
        color: Colors.transparent,
        elevation: 0,
        child: child,
      ),
    );
  }
}

class _DefaultRectTween extends RectTween {
  _DefaultRectTween(
    Rect? begin,
    Rect? end,
  ) : super(begin: begin, end: end);

  @override
  Rect lerp(double t) {
    // Use a non-overshooting curve (easeOutBack overshoots past 0/1 and
    // compressed flying tiles/dialogs smaller than their minimum height).
    final curved = Curves.easeOutCubic.transform(t);
    return Rect.fromLTRB(
      lerpDouble(begin?.left, end?.left, curved) ?? 0,
      lerpDouble(begin?.top, end?.top, curved) ?? 0,
      lerpDouble(begin?.right, end?.right, curved) ?? 0,
      lerpDouble(begin?.bottom, end?.bottom, curved) ?? 0,
    );
  }
}
