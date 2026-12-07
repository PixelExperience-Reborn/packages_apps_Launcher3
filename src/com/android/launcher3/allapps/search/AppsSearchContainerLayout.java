/*
 * Copyright (C) 2017 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.allapps.search;

import static android.view.View.MeasureSpec.EXACTLY;
import static android.view.View.MeasureSpec.getSize;
import static android.view.View.MeasureSpec.makeMeasureSpec;

import static com.android.launcher3.Utilities.prefixTextWithIcon;
import static com.android.launcher3.icons.IconNormalizer.ICON_VISIBLE_AREA_FACTOR;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.Selection;
import android.text.SpannableStringBuilder;
import android.text.method.TextKeyListener;
import android.util.AttributeSet;
import android.util.StateSet;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup.MarginLayoutParams;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;

import androidx.annotation.Nullable;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.ExtendedEditText;
import com.android.launcher3.Insettable;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.allapps.ActivityAllAppsContainerView;
import com.android.launcher3.allapps.AllAppsStore;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.allapps.SearchUiManager;
import com.android.launcher3.qsb.QsbActions;
import com.android.launcher3.search.SearchCallback;
import com.android.launcher3.util.Themes;
import com.android.launcher3.views.ActivityContext;

import java.util.ArrayList;

/**
 * Layout to contain the All-apps search UI.
 */
public class AppsSearchContainerLayout extends ExtendedEditText
        implements SearchUiManager, SearchCallback<AdapterItem>,
        AllAppsStore.OnUpdateListener, Insettable {

    private final ActivityContext mLauncher;
    private final AllAppsSearchBarController mSearchBarController;
    private final SpannableStringBuilder mSearchQueryBuilder;

    private ActivityAllAppsContainerView<?> mAppsView;

    // The amount of pixels to shift down and overlap with the rest of the content.
    private final int mContentOverlap;

    // PixelExperience-Reborn: with the Google app as search engine the box is laid out as the
    // Pixel one, the "G" at the start and voice search and visual search at the end, without a
    // visible hint. With any other engine it stays the AOSP box.
    private final CharSequence mIconHint;
    private final ColorStateList mHintColors;
    private final int mDefaultGravity;
    private final int mDefaultPaddingStart;
    private final int mDefaultPaddingEnd;
    private final Drawable mLogo;
    private final Drawable mVoiceIcon;
    private final Drawable mLensIcon;
    private final RippleDrawable mVoiceRipple;
    private final RippleDrawable mLensRipple;
    private final int mIconSize;
    private final int mButtonSize;
    private final int mLogoMargin;
    private final int mTextMargin;
    private final int mButtonsMargin;
    private final Rect mVoiceRect = new Rect();
    private final Rect mLensRect = new Rect();
    private boolean mPixelStyle;
    @Nullable private Intent mVoiceIntent;
    @Nullable private Intent mLensIntent;
    @Nullable private Intent mPressedIntent;

    public AppsSearchContainerLayout(Context context) {
        this(context, null);
    }

    public AppsSearchContainerLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AppsSearchContainerLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        mLauncher = ActivityContext.lookupContext(context);
        mSearchBarController = new AllAppsSearchBarController();

        mSearchQueryBuilder = new SpannableStringBuilder();
        Selection.setSelection(mSearchQueryBuilder, 0);
        setHint(prefixTextWithIcon(getContext(), R.drawable.ic_allapps_search, getHint()));

        mContentOverlap =
                getResources().getDimensionPixelSize(R.dimen.all_apps_search_bar_content_overlap);

        mIconHint = getHint();
        mHintColors = getHintTextColors();
        mDefaultGravity = getGravity();
        mDefaultPaddingStart = getPaddingStart();
        mDefaultPaddingEnd = getPaddingEnd();
        mIconSize = getResources().getDimensionPixelSize(R.dimen.qsb_themed_bar_icon_size);
        mButtonSize = getResources().getDimensionPixelSize(R.dimen.qsb_search_icon_tap_size);
        mLogoMargin = getResources().getDimensionPixelSize(R.dimen.all_apps_search_logo_margin);
        mTextMargin = getResources().getDimensionPixelSize(R.dimen.all_apps_search_text_margin);
        mButtonsMargin =
                getResources().getDimensionPixelSize(R.dimen.all_apps_search_buttons_margin);
        int iconColor = context.getColor(R.color.materialColorOnSurfaceVariant);
        mLogo = context.getDrawable(R.drawable.ic_qsb_google_g);
        mVoiceIcon = tinted(context, R.drawable.ic_qsb_mic, iconColor);
        mLensIcon = tinted(context, R.drawable.ic_qsb_lens, iconColor);
        ColorStateList highlight = ColorStateList.valueOf(
                Themes.getAttrColor(context, android.R.attr.colorControlHighlight));
        mVoiceRipple = new RippleDrawable(highlight, null, null);
        mLensRipple = new RippleDrawable(highlight, null, null);
        for (RippleDrawable ripple : new RippleDrawable[] {mVoiceRipple, mLensRipple}) {
            ripple.setRadius(mButtonSize / 2);
            ripple.setCallback(this);
        }
    }

    private static Drawable tinted(Context context, int res, int color) {
        Drawable drawable = context.getDrawable(res).mutate();
        drawable.setTint(color);
        return drawable;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mAppsView.getAppsStore().addUpdateListener(this);
        updateSearchStyle();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mAppsView.getAppsStore().removeUpdateListener(this);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // Update the width to match the grid padding
        DeviceProfile dp = mLauncher.getDeviceProfile();
        int myRequestedWidth = getSize(widthMeasureSpec);
        int rowWidth = myRequestedWidth - mAppsView.getActiveRecyclerView().getPaddingLeft()
                - mAppsView.getActiveRecyclerView().getPaddingRight();

        int cellWidth = DeviceProfile.calculateCellWidth(rowWidth,
                dp.getWorkspaceProfile().getCellLayoutBorderSpacePx().x,
                dp.getHotseatProfile().getNumShownIcons());
        int iconVisibleSize =
                Math.round(ICON_VISIBLE_AREA_FACTOR * dp.getWorkspaceProfile().getIconSizePx());
        int iconPadding = cellWidth - iconVisibleSize;

        // The AOSP paddings: the Pixel layout moves the text inside the box, not its edges.
        int myWidth = rowWidth - iconPadding + mDefaultPaddingStart + mDefaultPaddingEnd;
        super.onMeasure(makeMeasureSpec(myWidth, EXACTLY), heightMeasureSpec);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);

        // Shift the widget horizontally so that its centered in the parent (b/63428078)
        View parent = (View) getParent();
        int availableWidth = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
        int myWidth = right - left;
        int expectedLeft = parent.getPaddingLeft() + (availableWidth - myWidth) / 2;
        int shift = expectedLeft - left;
        setTranslationX(shift);

        offsetTopAndBottom(mContentOverlap);
    }

    @Override
    public void initializeSearch(ActivityAllAppsContainerView<?> appsView) {
        mAppsView = appsView;
        mSearchBarController.initialize(
                new DefaultAppSearchAlgorithm(getContext(), mLauncher.getUiExecutor(), true),
                this, mLauncher, this);
    }

    @Override
    public void onAppsUpdated() {
        mSearchBarController.refreshSearchResult();
        // The Google app or Lens may have been installed, updated or removed.
        updateSearchStyle();
    }

    /** Lays the box out for the current search engine and the apps that handle its buttons. */
    private void updateSearchStyle() {
        Context context = getContext();
        String pkg = QsbActions.searchPackage(context);
        boolean pixelStyle = QsbActions.isGoogle(pkg);
        mVoiceIntent = pixelStyle ? QsbActions.voiceSearchIntent(context, pkg) : null;
        mLensIntent = pixelStyle ? QsbActions.lensIntent(context) : null;
        mPixelStyle = pixelStyle;
        if (pixelStyle) {
            // No visible hint, as on Pixel; it is still read by accessibility services.
            setHint(context.getString(R.string.all_apps_search_bar_hint));
            setHintTextColor(Color.TRANSPARENT);
            setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            int buttons = (mVoiceIntent != null ? 1 : 0) + (mLensIntent != null ? 1 : 0);
            int end = buttons > 0 ? buttons * mButtonSize + mButtonsMargin : mLogoMargin;
            setPaddingRelative(mLogoMargin + mIconSize + mTextMargin, getPaddingTop(), end,
                    getPaddingBottom());
        } else {
            setHint(mIconHint);
            setHintTextColor(mHintColors);
            setGravity(mDefaultGravity);
            setPaddingRelative(mDefaultPaddingStart, getPaddingTop(), mDefaultPaddingEnd,
                    getPaddingBottom());
        }
        updateIconBounds();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateIconBounds();
    }

    @Override
    public void onRtlPropertiesChanged(int layoutDirection) {
        super.onRtlPropertiesChanged(layoutDirection);
        updateIconBounds();
    }

    private void updateIconBounds() {
        int width = getWidth();
        int height = getHeight();
        if (width == 0 || height == 0) {
            return;
        }
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int iconTop = (height - mIconSize) / 2;
        int logoLeft = rtl ? width - mLogoMargin - mIconSize : mLogoMargin;
        mLogo.setBounds(logoLeft, iconTop, logoLeft + mIconSize, iconTop + mIconSize);
        // From the end: visual search last, voice search before it.
        int slot = placeButton(mLensIntent, mLensRect, mLensIcon, mLensRipple, 0, rtl);
        placeButton(mVoiceIntent, mVoiceRect, mVoiceIcon, mVoiceRipple, slot, rtl);
    }

    private int placeButton(@Nullable Intent intent, Rect rect, Drawable icon,
            RippleDrawable ripple, int slot, boolean rtl) {
        if (intent == null) {
            rect.setEmpty();
            return slot;
        }
        int fromEnd = mButtonsMargin + slot * mButtonSize;
        int left = rtl ? fromEnd : getWidth() - fromEnd - mButtonSize;
        rect.set(left, 0, left + mButtonSize, getHeight());
        int iconLeft = left + (mButtonSize - mIconSize) / 2;
        int iconTop = (getHeight() - mIconSize) / 2;
        icon.setBounds(iconLeft, iconTop, iconLeft + mIconSize, iconTop + mIconSize);
        int radius = mButtonSize / 2;
        ripple.setBounds(rect.centerX() - radius, rect.centerY() - radius,
                rect.centerX() + radius, rect.centerY() + radius);
        return slot + 1;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!mPixelStyle) {
            return;
        }
        // The icons stay in place while the text scrolls horizontally.
        canvas.save();
        canvas.translate(getScrollX(), getScrollY());
        mLogo.draw(canvas);
        if (mVoiceIntent != null) {
            mVoiceRipple.draw(canvas);
            mVoiceIcon.draw(canvas);
        }
        if (mLensIntent != null) {
            mLensRipple.draw(canvas);
            mLensIcon.draw(canvas);
        }
        canvas.restore();
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return who == mVoiceRipple || who == mLensRipple || super.verifyDrawable(who);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (mPixelStyle) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mPressedIntent = buttonAt(ev.getX(), ev.getY());
                if (mPressedIntent != null) {
                    rippleOf(mPressedIntent).setHotspot(ev.getX(), ev.getY());
                    rippleOf(mPressedIntent).setState(
                            new int[] {android.R.attr.state_pressed, android.R.attr.state_enabled});
                    return true;
                }
            } else if (mPressedIntent != null) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    Intent pressed = mPressedIntent;
                    mPressedIntent = null;
                    rippleOf(pressed).setState(StateSet.NOTHING);
                    if (action == MotionEvent.ACTION_UP
                            && buttonAt(ev.getX(), ev.getY()) == pressed) {
                        launch(pressed);
                    }
                }
                return true;
            }
        }
        return super.onTouchEvent(ev);
    }

    @Nullable
    private Intent buttonAt(float x, float y) {
        if (mVoiceIntent != null && mVoiceRect.contains((int) x, (int) y)) {
            return mVoiceIntent;
        }
        if (mLensIntent != null && mLensRect.contains((int) x, (int) y)) {
            return mLensIntent;
        }
        return null;
    }

    private RippleDrawable rippleOf(Intent intent) {
        return intent == mVoiceIntent ? mVoiceRipple : mLensRipple;
    }

    private void launch(Intent intent) {
        mLauncher.startActivitySafely(this, QsbActions.launchIntent(intent), null);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (mVoiceIntent != null) {
            info.addAction(new AccessibilityAction(R.id.action_qsb_voice_search,
                    getContext().getString(R.string.qsb_voice_search)));
        }
        if (mLensIntent != null) {
            info.addAction(new AccessibilityAction(R.id.action_qsb_lens,
                    getContext().getString(R.string.qsb_lens)));
        }
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == R.id.action_qsb_voice_search && mVoiceIntent != null) {
            launch(mVoiceIntent);
            return true;
        }
        if (action == R.id.action_qsb_lens && mLensIntent != null) {
            launch(mLensIntent);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override
    public void resetSearch() {
        mSearchBarController.reset();
    }

    @Override
    public boolean isSearchQueryEmpty() {
        String query = Utilities.trim(getEditableText().toString());
        return query.isEmpty();
    }

    @Override
    public void preDispatchKeyEvent(KeyEvent event) {
        // Determine if the key event was actual text, if so, focus the search bar and then dispatch
        // the key normally so that it can process this key event
        if (!mSearchBarController.isSearchFieldFocused() &&
                event.getAction() == KeyEvent.ACTION_DOWN) {
            final int unicodeChar = event.getUnicodeChar();
            final boolean isKeyNotWhitespace = unicodeChar > 0 &&
                    !Character.isWhitespace(unicodeChar) && !Character.isSpaceChar(unicodeChar);
            if (isKeyNotWhitespace) {
                boolean gotKey = TextKeyListener.getInstance().onKeyDown(this, mSearchQueryBuilder,
                        event.getKeyCode(), event);
                if (gotKey && mSearchQueryBuilder.length() > 0) {
                    mSearchBarController.focusSearchField();
                }
            }
        }
    }

    @Override
    public void onSearchResult(String query, ArrayList<AdapterItem> items) {
        if (items != null) {
            mAppsView.setSearchResults(items);
        }
    }

    @Override
    public void clearSearchResult() {
        // Clear the search query
        mSearchQueryBuilder.clear();
        mSearchQueryBuilder.clearSpans();
        Selection.setSelection(mSearchQueryBuilder, 0);
        mAppsView.onClearSearchResult();
    }

    @Override
    public void setInsets(Rect insets) {
        MarginLayoutParams mlp = (MarginLayoutParams) getLayoutParams();
        mlp.topMargin = insets.top;
        requestLayout();
    }

    @Override
    public ExtendedEditText getEditText() {
        return this;
    }
}
