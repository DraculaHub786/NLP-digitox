import 'package:flutter/material.dart';
import 'package:nlp_digitox/config/design_tokens.dart';
import 'package:nlp_digitox/ui/transitions/default_page_transition_builder.dart';
import 'package:skeletonizer/skeletonizer.dart';

class AppTheme {
  // Botanical fern seed — the app accents stay green by default and the
  // user's accent-color picker can still override `primary` via seedColor.
  static const _kSeedColor = Color(0xFF6E8460);

  static final _kShimmerEffect = ShimmerEffect(
    highlightColor: Colors.white.withValues(alpha: 0.6),
    baseColor: Colors.grey.withValues(alpha: 0.3),
  );

  /// Custom transition for page routes with smooth animations
  static const _kPageTransitionTheme = PageTransitionsTheme(
    builders: {TargetPlatform.android: DefaultPageTransitionsBuilder()},
  );

  static final materialColors = <String, MaterialColor>{
    'Forest Green': _createMaterialColor(const Color(0xFF1F2E23)),
    'Turquoise': _createMaterialColor(const Color(0xFF4DD6D9)),
    'Teal': Colors.teal,
    'Cyan': Colors.cyan,
    'Light Blue': Colors.lightBlue,
    'Blue': Colors.blue,
    'Indigo': Colors.indigo,
    'Purple': Colors.purple,
    'Deep Purple': Colors.deepPurple,
    'Pink': Colors.pink,
    'Red': Colors.red,
    'Deep Orange': Colors.deepOrange,
    'Orange': Colors.orange,
    'Amber': Colors.amber,
    'Yellow': Colors.yellow,
    'Lime': Colors.lime,
    'Light Green': Colors.lightGreen,
    'Green': Colors.green,
    'Blue Grey': Colors.blueGrey,
    'Brown': Colors.brown,
    'Grey': Colors.grey,
  };

  /// Helper to create MaterialColor from Color
  static MaterialColor _createMaterialColor(Color color) {
    final strengths = <double>[.05];
    final swatch = <int, Color>{};
    final int r = color.r.round(), g = color.g.round(), b = color.b.round();

    for (int i = 1; i < 10; i++) {
      strengths.add(0.1 * i);
    }
    for (final strength in strengths) {
      final double ds = 0.5 - strength;
      swatch[(strength * 1000).round()] = Color.fromRGBO(
        r + ((ds < 0 ? r : (255 - r)) * ds).round(),
        g + ((ds < 0 ? g : (255 - g)) * ds).round(),
        b + ((ds < 0 ? b : (255 - b)) * ds).round(),
        1,
      );
    }
    return MaterialColor(color.toARGB32(), swatch);
  }

  static ThemeData darkTheme({Color? seedColor, required bool isAmoled}) {
    final generatedScheme = ColorScheme.fromSeed(
      seedColor: seedColor ?? _kSeedColor,
      brightness: Brightness.dark,
      surface: isAmoled ? DesignPalette.amoledBg : DesignPalette.darkBg1,
    );

    final colorScheme = isAmoled
        ? generatedScheme.copyWith(
            surface: DesignPalette.amoledBg,
            surfaceContainerLowest: DesignPalette.amoledBg,
            surfaceContainerLow: DesignPalette.amoledSurface,
            surfaceContainer: const Color(0xFF141414),
            surfaceContainerHigh: DesignPalette.amoledSurfaceHigh,
            surfaceContainerHighest: const Color(0xFF202020),
            outlineVariant: DesignPalette.amoledBorder,
          )
        : generatedScheme;

    final base = ThemeData.from(
      useMaterial3: true,
      colorScheme: colorScheme,
    );

    return base.copyWith(
      pageTransitionsTheme: _kPageTransitionTheme,
      textTheme: base.textTheme.apply(fontFamily: 'Alice'),
      primaryTextTheme: base.primaryTextTheme.apply(fontFamily: 'Alice'),
      scaffoldBackgroundColor:
          isAmoled ? DesignPalette.amoledBg : DesignPalette.darkBg1,
      extensions: [
        SkeletonizerConfigData.dark(effect: _kShimmerEffect),
        AmoledTheme(enabled: isAmoled),
      ],
      // Tonal surface card theme — elevated charcoal + crisp hairline border
      // in AMOLED mode so cards never disappear into pure black.
      cardTheme: CardThemeData(
        color: isAmoled
            ? DesignPalette.amoledSurface
            : AccentPalette.surface(true),
        elevation: 0,
        margin: const EdgeInsets.symmetric(
          horizontal: Spacing.screenH,
          vertical: Spacing.sm,
        ),
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(Radii.md),
          side: BorderSide(
            color: isAmoled
                ? DesignPalette.amoledBorder
                : DesignPalette.darkGlassBorder.withValues(alpha: 0.5),
            width: isAmoled ? 0.75 : 0.5,
          ),
        ),
      ),
      // Orange CTA theme app-wide.
      elevatedButtonTheme: ElevatedButtonThemeData(
        style: ElevatedButton.styleFrom(
          backgroundColor: AccentPalette.orange,
          foregroundColor: Colors.white,
          elevation: 0,
          padding: const EdgeInsets.symmetric(
            horizontal: Spacing.xl,
            vertical: 14,
          ),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(Radii.sm),
          ),
          textStyle: const TextStyle(
            fontFamily: 'Alice',
            fontSize: 16,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
      // Input decoration with orange focus border.
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: isAmoled
            ? DesignPalette.amoledSurfaceHigh
            : DesignPalette.darkBg2.withValues(alpha: 0.6),
        contentPadding: const EdgeInsets.symmetric(
          horizontal: Spacing.base,
          vertical: Spacing.md,
        ),
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(Radii.sm),
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(Radii.sm),
          borderSide: isAmoled
              ? const BorderSide(color: DesignPalette.amoledBorder, width: 0.6)
              : BorderSide.none,
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(Radii.sm),
          borderSide: const BorderSide(
            color: AccentPalette.orange,
            width: 1.5,
          ),
        ),
        hintStyle: TextStyle(
          fontFamily: 'Alice',
          color: DesignPalette.subInk(true).withValues(alpha: 0.6),
          fontSize: 14,
        ),
      ),
      // Dialogs remain clearly separated from pure black in AMOLED mode.
      dialogTheme: isAmoled
          ? DialogThemeData(
              backgroundColor: DesignPalette.amoledSurface,
              surfaceTintColor: Colors.transparent,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(Radii.lg),
                side: const BorderSide(
                  color: DesignPalette.amoledBorder,
                  width: 0.75,
                ),
              ),
            )
          : null,
      // Bottom sheet with rounded top + drag handle.
      bottomSheetTheme: BottomSheetThemeData(
        backgroundColor: isAmoled
            ? DesignPalette.amoledSurface
            : DesignPalette.darkBg1,
        shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(Radii.xl)),
        ),
        dragHandleColor: DesignPalette.subInk(true).withValues(alpha: 0.35),
        dragHandleSize: const Size(36, 4),
      ),
      // Orange selected switches.
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.resolveWith(
          (states) => states.contains(WidgetState.selected)
              ? Colors.white
              : DesignPalette.subInk(true),
        ),
        trackColor: WidgetStateProperty.resolveWith(
          (states) => states.contains(WidgetState.selected)
              ? AccentPalette.orange
              : (isAmoled
                  ? DesignPalette.amoledBorder
                  : DesignPalette.darkGlassBorder),
        ),
      ),
      // Modern app bar theme
      appBarTheme: AppBarTheme(
        elevation: 0,
        centerTitle: true,
        backgroundColor: Colors.transparent,
        foregroundColor: DesignPalette.darkInk,
      ),
    );
  }

  static ThemeData lightTheme({Color? seedColor}) {
    final base = ThemeData.from(
      useMaterial3: true,
      colorScheme: ColorScheme.fromSeed(
        seedColor: seedColor ?? _kSeedColor,
        brightness: Brightness.light,
        surface: DesignPalette.lightBg0,
      ),
    );

    return base.copyWith(
      pageTransitionsTheme: _kPageTransitionTheme,
      textTheme: base.textTheme.apply(fontFamily: 'Alice'),
      primaryTextTheme: base.primaryTextTheme.apply(fontFamily: 'Alice'),
      scaffoldBackgroundColor: DesignPalette.lightBg0,
      extensions: [
        SkeletonizerConfigData(effect: _kShimmerEffect),
      ],
      // Tonal surface card theme — soft shadow + thin border, no blur.
      cardTheme: CardThemeData(
        color: AccentPalette.surface(false),
        elevation: 0,
        margin: const EdgeInsets.symmetric(
          horizontal: Spacing.screenH,
          vertical: Spacing.sm,
        ),
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(Radii.md),
          side: BorderSide(
            color:
                DesignPalette.lightGlassBorder.withValues(alpha: 0.5),
            width: 0.5,
          ),
        ),
      ),
      // Orange CTA theme app-wide.
      elevatedButtonTheme: ElevatedButtonThemeData(
        style: ElevatedButton.styleFrom(
          backgroundColor: AccentPalette.orange,
          foregroundColor: Colors.white,
          elevation: 0,
          padding: const EdgeInsets.symmetric(
            horizontal: Spacing.xl,
            vertical: 14,
          ),
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(Radii.sm),
          ),
          textStyle: const TextStyle(
            fontFamily: 'Alice',
            fontSize: 16,
            fontWeight: FontWeight.w600,
          ),
        ),
      ),
      // Input decoration with orange focus border.
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: DesignPalette.lightBg2.withValues(alpha: 0.6),
        contentPadding: const EdgeInsets.symmetric(
          horizontal: Spacing.base,
          vertical: Spacing.md,
        ),
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(Radii.sm),
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(Radii.sm),
          borderSide: BorderSide.none,
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(Radii.sm),
          borderSide: const BorderSide(
            color: AccentPalette.orange,
            width: 1.5,
          ),
        ),
        hintStyle: TextStyle(
          fontFamily: 'Alice',
          color: DesignPalette.subInk(false).withValues(alpha: 0.6),
          fontSize: 14,
        ),
      ),
      // Bottom sheet with rounded top + drag handle.
      bottomSheetTheme: BottomSheetThemeData(
        backgroundColor: DesignPalette.lightBg0,
        shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(Radii.xl)),
        ),
        dragHandleColor: DesignPalette.subInk(false).withValues(alpha: 0.3),
        dragHandleSize: const Size(36, 4),
      ),
      // Orange selected switches.
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.resolveWith(
          (states) => states.contains(WidgetState.selected)
              ? Colors.white
              : DesignPalette.subInk(false),
        ),
        trackColor: WidgetStateProperty.resolveWith(
          (states) => states.contains(WidgetState.selected)
              ? AccentPalette.orange
              : DesignPalette.lightGlassBorder,
        ),
      ),
      // Modern app bar theme
      appBarTheme: AppBarTheme(
        elevation: 0,
        centerTitle: true,
        backgroundColor: Colors.transparent,
        foregroundColor: DesignPalette.lightInk,
      ),
    );
  }
}
