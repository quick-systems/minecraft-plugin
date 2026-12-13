package dev.xkotelek.quickshop.update;

import java.io.IOException;
import java.net.URL;

public interface UpdateHttp {

    Response get(URL url, String accept, int maxBytes) throws IOException;

    final class Response {
        public final int status;
        public final String location;
        public final byte[] body;

        public Response(int status, String location, byte[] body) {
            this.status = status;
            this.location = location;
            this.body = body == null ? new byte[0] : body;
        }

        public boolean redirect() {
            return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
        }
    }
}
