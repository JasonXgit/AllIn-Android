/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.util;

import android.app.Application;
import android.content.Context;
import android.net.Uri;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.ParameterizedRobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.Arrays;
import java.util.Collection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeFalse;

@RunWith(ParameterizedRobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = Application.class)
public class UriUtilTest_isValidExternalUri {

  private final String  input;
  private final boolean output;

  /** AllIn: replaced by the real package name in the test, because ours is not Signal's. */
  private static final String APPLICATION_ID = "APPLICATION_ID";

  @ParameterizedRobolectricTestRunner.Parameters
  public static Collection<Object[]> data() {
    return Arrays.asList(new Object[][]{
        { "content://other.app.package.name.org/path/public.txt",             true  },
        { "content://" + APPLICATION_ID + ".part/part/42",                   false },
        { "content://" + APPLICATION_ID + ".blob/blob/42",                   false },
        { "content://" + APPLICATION_ID + ".avatar/avatar/42",               false },
        { "content://" + APPLICATION_ID + ".fileprovider/external_files/f",  false },
        { "content://0@" + APPLICATION_ID + ".part/part/42",                 false },
        { "content://10@" + APPLICATION_ID + ".blob/blob/42",                false },
        { "content://0@0@" + APPLICATION_ID + ".part/part/42",               false },
        { "content://0@other.app.package.name.org/path/public.txt",           true  },
        { "file:///sdcard/public.txt",                                        true  },
        {"file:///data/data/" + APPLICATION_ID + "/private.txt",              false },
        {"file:///any/path/with/package/name/" + APPLICATION_ID,              false },
        {"file:///" + APPLICATION_ID + "/any/path/with/package/name",         false },
        { "file:///any/path/../with/back/references/private.txt",             false },
        { "file:///any/path/with/back/references/../private.txt",             false },
        { "file:///../any/path/with/back/references/private.txt",             false },
        { "file:///encoded/back/reference/%2F..%2F..path%2Fto%2Fprivate.txt", false },
        { "file:///public/%2E%2E%2Fprivate%2Fprivate.txt",                    false },
        { "file:///data/no/paths/in/data",                                    false },
        { "file://",                                                          false },
    });
  }

  public UriUtilTest_isValidExternalUri(String input, boolean output) {
    this.input  = input;
    this.output = output;
  }

  @Test
  public void parse() {
    Context context = ApplicationProvider.getApplicationContext();
    Uri     uri     = Uri.parse(input.replace(APPLICATION_ID, context.getPackageName()));

    // Windows has no /sdcard: there the full path starts with a drive letter, so no file:// path can count as valid
    assumeFalse(output && input.startsWith("file:") && File.separatorChar == '\\');

    assertEquals(output, UriUtil.isValidExternalUri(context, uri));
  }
}
