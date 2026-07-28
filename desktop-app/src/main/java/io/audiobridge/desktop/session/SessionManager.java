package io.audiobridge.desktop.session;


import io.netty.channel.Channel;


import java.util.concurrent.ConcurrentHashMap;



public class SessionManager {


    private final ConcurrentHashMap<String,Channel>
            sessions =
            new ConcurrentHashMap<>();




    public void add(
            String id,
            Channel channel
    ){

        sessions.put(
                id,
                channel
        );

    }




    public void remove(
            String id
    ){

        if(id != null){

            sessions.remove(id);

        }

    }


    public void closeAll(){

        Channel[] channels =
                sessions.values()
                        .toArray(Channel[]::new);

        for(Channel channel : channels){

            channel.close()
                    .syncUninterruptibly();

        }

        sessions.clear();

    }





    public int size(){

        return sessions.size();

    }


}
