package com.zipinfo.data.fetch;

import java.io.IOException;
import java.net.URI;

/** GET 하나를 하는 자리. 실제는 {@link Http}이고, 시험은 실패를 꾸며 넣는다(예외 글에 키가 든 경우 등). */
public interface Transport {
    Http.Response get(URI uri, String userAgent) throws IOException, InterruptedException;
}
