
import 'package:app_links/app_links.dart';
import 'package:flutter/material.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:nlp_digitox/config/navigation/app_routes.dart';
import 'package:nlp_digitox/config/navigation/app_routes_observer.dart';
import 'package:nlp_digitox/initializer.dart';

/// A service class responsible for handling deep link and navigation to different routes externally without widget ui.
class NavigationService {
  /// Private constructor to enforce singleton pattern.
  NavigationService._();

  /// Singleton instance of the [NavigationService].
  static final NavigationService instance = NavigationService._();

  /// Global key used for navigation
  static final GlobalKey<NavigatorState> navigatorKey =
      GlobalKey<NavigatorState>();

  // NOTE: To test  => adb shell am start -W -a android.intent.action.VIEW -d "com.nlp.digitox://open/settings?tab=1" com.nlp.digitox.debug
  /// App links package instance
  final _appLinks = AppLinks();

  /// Go to the initial screen after the splash screen.
  /// Forwards user to desired screen if initial deep link have path
  /// otherwise to home screen.
  ///
  /// Should be called from splash screen after authentication if access is protected
  /// or Onboarding Screen after setup
  Future<void> init({required bool showChangeLogsToo}) async {
    /// Initialize services shortly after the home screen is up.
    ///
    /// This used to wait 10 seconds. For all that time the app had no sync,
    /// schedule rebuild or health check running, so the first screen sat on
    /// stale data. The work still runs off the build/navigation path, so it
    /// no longer blocks the frame that opened the home screen.
    Future.delayed(
      const Duration(milliseconds: 300),
      Initializer.initializeServicesAndSchedules,
    );

    /// Listen to changes and handle deep links when their is a valid link either on app startup
    /// or even when app is active.
    _appLinks.uriLinkStream.listen(
      (uri) {
        if (AppRoutes.routes.keys.contains(uri.path)) {
          _goToRoute(
            uri.path,
            parameters: uri.queryParameters,
          );
        }
      },
    );

    /// Fetch initial deep link
    final initialUri = await _appLinks.getInitialLink();
    if (initialUri == null) {
      await _goToRoute(AppRoutes.homePath, replaceCurrent: true);
    }

    /// Now push the changelog screen if needed
    if (showChangeLogsToo) {
      await Future.delayed(5.seconds);
      await _goToRoute(AppRoutes.changeLogsPath);
    }
  }

  /// Public entry point for navigating from non-widget code (e.g., notification
  /// tap handlers) where no BuildContext exists. Uses the same guarded,
  /// duplicate-protected push/replace logic as deep links.
  Future<void> goToRoute(
    String routePath, {
    Map<String, String>? parameters,
  }) =>
      _goToRoute(routePath, parameters: parameters);

  /// Forwards or push the new route with the arguments based on the [replaceCurrent].
  /// It checks the current route before pushing the new route and guarantee
  /// no duplicate routes on top of each other.
  ///
  /// If [replaceCurrent] is TRUE the route is replaced otherwise pushed to the current route
  Future<void> _goToRoute(
    String routePath, {
    Map<String, String>? parameters,
    bool replaceCurrent = false,
  }) async {
    try {
      /// If mounted to any widgets
      if (!(navigatorKey.currentState?.mounted ?? false)) return;

      // Get the current route
      final currentRoute = AppRoutesObserver.instance.currentRoute;

      if (!replaceCurrent &&
          currentRoute != routePath &&
          currentRoute != AppRoutes.rootSplashPath) {
        /// Push on top
        navigatorKey.currentState?.pushNamed(
          routePath,
          arguments: parameters,
        );
      } else {
        /// Replace top
        navigatorKey.currentState?.pushReplacementNamed(
          routePath,
          arguments: parameters,
        );
      }
    } catch (e) {
      debugPrint("NavigationService._goToRoute(): Error while navigating: $e");
    }
  }
}
