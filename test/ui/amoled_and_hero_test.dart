import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/config/app_themes.dart';
import 'package:nlp_digitox/config/design_tokens.dart';
import 'package:nlp_digitox/l10n/generated/app_localizations.dart';
import 'package:nlp_digitox/ui/common/default_dropdown_tile.dart';
import 'package:nlp_digitox/ui/common/glass_nav_bar.dart';
import 'package:nlp_digitox/ui/common/surface_card.dart';
import 'package:nlp_digitox/ui/common/treated_background_image.dart';

void main() {
  group('AMOLED dark mode', () {
    testWidgets('uses true black backdrop with distinct elevated surfaces',
        (tester) async {
      late bool amoledEnabled;
      late ThemeData theme;

      await tester.pumpWidget(
        MaterialApp(
          theme: AppTheme.lightTheme(),
          darkTheme: AppTheme.darkTheme(isAmoled: true),
          themeMode: ThemeMode.dark,
          home: Builder(
            builder: (context) {
              amoledEnabled = AmoledTheme.isEnabled(context);
              theme = Theme.of(context);
              return const Scaffold(
                body: TreatedBackgroundImage(
                  child: Center(
                    child: SurfaceCard(
                      child: Text('Visible card'),
                    ),
                  ),
                ),
              );
            },
          ),
        ),
      );

      expect(amoledEnabled, isTrue);
      expect(theme.scaffoldBackgroundColor, DesignPalette.amoledBg);
      expect(theme.colorScheme.surface, DesignPalette.amoledBg);
      expect(theme.cardTheme.color, isNot(DesignPalette.amoledBg));
      expect(theme.colorScheme.surfaceContainerLow,
          isNot(DesignPalette.amoledBg));
      expect(theme.dialogTheme.backgroundColor, DesignPalette.amoledSurface);
      expect(theme.inputDecorationTheme.fillColor,
          DesignPalette.amoledSurfaceHigh);
      expect(theme.bottomSheetTheme.backgroundColor,
          DesignPalette.amoledSurface);

      // Background swaps photo/scrim for pure black ColoredBox.
      expect(find.byType(Image), findsNothing);
      final bgBoxes = tester.widgetList<ColoredBox>(find.byType(ColoredBox));
      expect(bgBoxes.any((b) => b.color == DesignPalette.amoledBg), isTrue);

      // SurfaceCard stays elevated above pure black with a crisp border.
      final cardContainer = tester.widget<Container>(
        find
            .descendant(
              of: find.byType(SurfaceCard),
              matching: find.byType(Container),
            )
            .first,
      );
      final decoration = cardContainer.decoration! as BoxDecoration;
      expect(decoration.color, DesignPalette.amoledSurface);
      expect(decoration.color, isNot(DesignPalette.amoledBg));
      expect(decoration.border, isNotNull);
    });

    testWidgets('non-AMOLED dark mode keeps forest backdrop and extension off',
        (tester) async {
      late bool amoledEnabled;
      late ThemeData theme;

      await tester.pumpWidget(
        MaterialApp(
          darkTheme: AppTheme.darkTheme(isAmoled: false),
          themeMode: ThemeMode.dark,
          home: Builder(
            builder: (context) {
              amoledEnabled = AmoledTheme.isEnabled(context);
              theme = Theme.of(context);
              return const Scaffold(
                body: TreatedBackgroundImage(
                  child: Text('Forest'),
                ),
              );
            },
          ),
        ),
      );

      expect(amoledEnabled, isFalse);
      expect(theme.scaffoldBackgroundColor, DesignPalette.darkBg1);
      expect(find.byType(Image), findsOneWidget);
    });

    testWidgets('GlassNavBar stays distinct and renders without overflow',
        (tester) async {
      await tester.pumpWidget(
        MaterialApp(
          darkTheme: AppTheme.darkTheme(isAmoled: true),
          themeMode: ThemeMode.dark,
          home: Scaffold(
            bottomNavigationBar: GlassNavBar(
              selectedIndex: 0,
              onDestinationSelected: (_) {},
              items: const [
                PillNavItem(
                  icon: Icons.home_outlined,
                  filledIcon: Icons.home,
                  label: 'Dashboard',
                ),
                PillNavItem(
                  icon: Icons.bar_chart_outlined,
                  filledIcon: Icons.bar_chart,
                  label: 'Statistics',
                ),
                PillNavItem(
                  icon: Icons.notifications_outlined,
                  filledIcon: Icons.notifications,
                  label: 'Alerts',
                ),
              ],
            ),
            body: const SizedBox.expand(),
          ),
        ),
      );

      expect(tester.takeException(), isNull);
    });
  });

  group('DefaultHero / DefaultDropdownTile transitions', () {
    testWidgets(
        'changing accent color and locale during Hero return flight has no overflow',
        (tester) async {
      tester.view.physicalSize = const Size(360, 740);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      var selectedColor = 'Forest Green';
      var localeCode = 'en';

      await tester.pumpWidget(
        StatefulBuilder(
          builder: (context, setState) {
            return MaterialApp(
              locale: Locale(localeCode),
              supportedLocales: AppLocalizations.supportedLocales,
              localizationsDelegates: const [
                AppLocalizations.delegate,
                GlobalMaterialLocalizations.delegate,
                GlobalWidgetsLocalizations.delegate,
                GlobalCupertinoLocalizations.delegate,
              ],
              darkTheme: AppTheme.darkTheme(
                seedColor: AppTheme.materialColors[selectedColor],
                isAmoled: true,
              ),
              themeMode: ThemeMode.dark,
              home: Scaffold(
                body: ListView(
                  padding: const EdgeInsets.all(20),
                  children: [
                    DefaultDropdownTile<String>(
                      titleText: 'Material Color',
                      value: selectedColor,
                      onSelected: (value) => setState(() {
                        selectedColor = value;
                        localeCode = 'de';
                      }),
                      items: [
                        DefaultDropdownItem(
                          label: 'Forest Green',
                          value: 'Forest Green',
                        ),
                        DefaultDropdownItem(
                          label: 'Indigo',
                          value: 'Indigo',
                        ),
                        DefaultDropdownItem(
                          label: 'Deep Orange',
                          value: 'Deep Orange',
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            );
          },
        ),
      );

      await tester.pumpAndSettle();

      // Open dropdown hero dialog.
      await tester.tap(find.text('Material Color'));
      for (var i = 0; i < 12; i++) {
        await tester.pump(const Duration(milliseconds: 50));
        expect(tester.takeException(), isNull);
      }
      await tester.pumpAndSettle();

      // Pick a new color (simultaneously switches locale & seed color) and
      // pump every intermediate frame of the return Hero flight.
      await tester.tap(find.text('Deep Orange'));
      for (var i = 0; i < 20; i++) {
        await tester.pump(const Duration(milliseconds: 35));
        expect(tester.takeException(), isNull);
      }
      await tester.pumpAndSettle();

      expect(find.text('Deep Orange'), findsOneWidget);
      expect(tester.takeException(), isNull);
    });
  });
}
