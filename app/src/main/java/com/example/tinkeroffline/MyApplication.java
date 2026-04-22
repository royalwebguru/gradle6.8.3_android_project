package com.example.tinkeroffline;

import com.tencent.tinker.loader.app.TinkerApplication;
import com.tencent.tinker.loader.shareutil.ShareConstants;

public class MyApplication extends TinkerApplication {

    public MyApplication() {
        super(
                ShareConstants.TINKER_ENABLE_ALL,
                "com.example.tinkeroffline.MyApplicationLike",
                "com.tencent.tinker.loader.TinkerLoader",
                false
        );
    }
}
